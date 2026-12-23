// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.backup

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

internal enum class ImportStatus {
    EXACT,
    MIGRATED,
    UNCHANGED,
    SOURCE_DEFAULT_SKIPPED,
    NEW_IN_CURRENT,
    MISSING_FROM_SOURCE,
    REMOVED,
    UNKNOWN_FROM_NEWER,
    MANUAL_REQUIRED,
    INVALID_VALUE,
    CONFLICT
}

internal enum class ImportReason {
    SAFE_EXACT_MATCH,
    SAFE_AFTER_MIGRATION,
    ALREADY_EXPLICIT_AND_EQUAL,
    SOURCE_WAS_IMPLICIT_DEFAULT,
    INTRODUCED_AFTER_BACKUP,
    PARTIAL_BACKUP_OMISSION,
    COMPLETE_BACKUP_MISSING_RECORD,
    REMOVED_FROM_CURRENT,
    CREATED_BY_NEWER_VERSION,
    VALUE_VERSION_NEWER,
    VALUE_MIGRATION_MISSING,
    RESTORE_POLICY_MANUAL,
    TYPE_OR_RANGE_INVALID,
    MULTIPLE_SOURCE_RECORDS
}

internal data class SettingWrite(
    val spec: SettingSpec,
    val value: SettingValue
)

internal data class ImportPlanEntry(
    val id: String,
    val spec: SettingSpec?,
    val status: ImportStatus,
    val source: BackupSetting?,
    val current: StoredSetting?,
    val proposed: SettingValue?,
    val willWrite: Boolean,
    val reason: ImportReason,
    val migrationNotes: List<String> = emptyList()
)

internal enum class PlanBlocker {
    CATALOG_MIGRATION_FAILED
}

internal sealed interface ImportSource {
    data class Bil(val document: SettingsBackupDocument) : ImportSource
    data class BiliRoaming(val matchedKeys: Int, val skippedKeys: Int) : ImportSource
}

internal data class ImportPlan(
    val source: ImportSource,
    val entries: List<ImportPlanEntry>,
    val currentFingerprint: String,
    val blockers: Set<PlanBlocker> = emptySet(),
    val migrationWarnings: List<String> = emptyList()
) {
    val writes: List<SettingWrite>
        get() = entries.filter(ImportPlanEntry::willWrite).map { entry ->
            SettingWrite(requireNotNull(entry.spec), requireNotNull(entry.proposed))
        }

    val effects: Set<ImportEffect>
        get() = writes.flatMapTo(linkedSetOf()) { it.spec.effects }

    val canApply: Boolean
        get() = blockers.isEmpty() && writes.isNotEmpty()

    fun count(status: ImportStatus): Int = entries.count { it.status == status }
}

internal data class MigrationStepResult(
    val records: List<BackupSetting>,
    val notesByResultId: Map<String, List<String>> = emptyMap(),
    val warnings: List<String> = emptyList()
)

/** 一次 catalog 升级可以观察完整记录集合，以显式支持 rename、split 和 merge。 */
internal interface CatalogMigration {
    val fromVersion: Int
    val toVersion: Int
    fun migrate(records: List<BackupSetting>): MigrationStepResult
}

internal data class SettingTombstone(
    val id: String,
    val removedInCatalogVersion: Int
)

internal sealed interface MigrationRun {
    data class Success(
        val records: List<BackupSetting>,
        val notesByResultId: Map<String, List<String>>,
        val warnings: List<String>
    ) : MigrationRun

    data class Unsupported(val blocker: PlanBlocker) : MigrationRun
}

internal class SettingsMigrationRegistry(
    migrations: List<CatalogMigration> = emptyList(),
    tombstones: List<SettingTombstone> = emptyList()
) {
    private val migrationsByVersion = migrations.associateBy(CatalogMigration::fromVersion)
    private val tombstonesById = tombstones.associateBy(SettingTombstone::id)

    init {
        check(migrationsByVersion.size == migrations.size) { "Duplicate catalog migration source version" }
        check(migrations.all { it.toVersion == it.fromVersion + 1 }) {
            "Catalog migrations must advance exactly one version"
        }
        check(tombstonesById.size == tombstones.size) { "Duplicate setting tombstone" }
    }

    fun migrate(
        sourceVersion: Int,
        targetVersion: Int,
        sourceRecords: List<BackupSetting>
    ): MigrationRun {
        if (sourceVersion >= targetVersion) {
            return MigrationRun.Success(sourceRecords, emptyMap(), emptyList())
        }
        var version = sourceVersion
        var records = sourceRecords
        val notes = linkedMapOf<String, MutableList<String>>()
        val warnings = mutableListOf<String>()
        while (version < targetVersion) {
            val migration = migrationsByVersion[version]
            if (migration == null) {
                // 文件逐项自描述；缺少迁移时仍可对同 id/同 valueVersion 的记录做安全子集恢复。
                warnings += "missing-catalog-migration:$version"
                break
            }
            val result = try {
                migration.migrate(records)
            } catch (_: RuntimeException) {
                return MigrationRun.Unsupported(PlanBlocker.CATALOG_MIGRATION_FAILED)
            }
            records = result.records
            result.notesByResultId.forEach { (id, values) ->
                notes.getOrPut(id, ::mutableListOf).addAll(values)
            }
            warnings += result.warnings
            version = migration.toVersion
        }
        return MigrationRun.Success(records, notes.mapValues { it.value.toList() }, warnings)
    }

    fun isRemoved(id: String, currentCatalogVersion: Int): Boolean =
        tombstonesById[id]?.removedInCatalogVersion?.let { it <= currentCatalogVersion } == true
}

/** 已发布 catalog 版本之间的显式迁移链；纯新增设置也登记恒等迁移，避免虚假缺失警告。 */
internal object SettingsCatalogMigrations {
    private fun identityMigration(fromVersion: Int): CatalogMigration = object : CatalogMigration {
        override val fromVersion = fromVersion
        override val toVersion = fromVersion + 1
        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    val current = SettingsMigrationRegistry(
        migrations = listOf(
            CatalogV1ToV2,
            CatalogV2ToV3,
            CatalogV3ToV4,
            CatalogV4ToV5,
            CatalogV5ToV6,
            CatalogV6ToV7,
            CatalogV7ToV8,
            CatalogV8ToV9,
            CatalogV9ToV10
        ) + (10 until 54).map(::identityMigration) +
            CatalogV54ToV55 +
            (55 until SettingsCatalog.CATALOG_VERSION).map(::identityMigration)
    )

    private object CatalogV1ToV2 : CatalogMigration {
        override val fromVersion = 1
        override val toVersion = 2

        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    /** v3 仅新增稳定 Mine 选择器；旧 id/标题规则原样保留，不做有损推断。 */
    private object CatalogV2ToV3 : CatalogMigration {
        override val fromVersion = 2
        override val toVersion = 3

        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    /** v4 仅新增 Material Color Spec 选项，旧记录无需变换。 */
    private object CatalogV3ToV4 : CatalogMigration {
        override val fromVersion = 3
        override val toVersion = 4

        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    /** v5 仅新增相关推荐匹配增强和推荐理由过滤设置，旧记录保持缺省关闭。 */
    private object CatalogV4ToV5 : CatalogMigration {
        override val fromVersion = 4
        override val toVersion = 5

        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    /** v6 仅新增相关推荐强力模式，旧记录保持缺省关闭。 */
    private object CatalogV5ToV6 : CatalogMigration {
        override val fromVersion = 5
        override val toVersion = 6

        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    /** v7–v10 为新增项或既有协议补齐，缺失的记录保持缺失，不能补写 false。 */
    private object CatalogV6ToV7 : CatalogMigration {
        override val fromVersion = 6
        override val toVersion = 7
        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    private object CatalogV7ToV8 : CatalogMigration {
        override val fromVersion = 7
        override val toVersion = 8
        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    private object CatalogV8ToV9 : CatalogMigration {
        override val fromVersion = 8
        override val toVersion = 9
        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    private object CatalogV9ToV10 : CatalogMigration {
        override val fromVersion = 9
        override val toVersion = 10
        override fun migrate(records: List<BackupSetting>) = MigrationStepResult(records)
    }

    /** 保留显式/缺省身份和重复记录，非法类型仍由导入规划器拒绝。 */
    private object CatalogV54ToV55 : CatalogMigration {
        override val fromVersion = 54
        override val toVersion = 55
        override fun migrate(records: List<BackupSetting>): MigrationStepResult {
            var changed = false
            val next = records.map { record ->
                if (record.id != "host.cards.acrylic.enabled") record else {
                    changed = true
                    val value = record.value
                    record.copy(id = "host.cards.material", value = if (record.valueVersion == 1 && value is SettingValue.Bool)
                        SettingValue.Text(if (value.value) "acrylic" else "original") else value)
                }
            }
            return MigrationStepResult(next, notesByResultId = if (changed)
                mapOf("host.cards.material" to listOf("card-acrylic-to-material")) else emptyMap())
        }
    }
}

internal class SettingsImportPlanner(
    private val catalog: List<SettingSpec> = SettingsCatalog.specs,
    private val currentCatalogVersion: Int = SettingsCatalog.CATALOG_VERSION,
    private val migrations: SettingsMigrationRegistry = SettingsCatalogMigrations.current
) {

    fun plan(bytes: ByteArray, current: SettingsSnapshot): ImportPlan =
        if (BiliRoamingBackup.isXml(bytes)) {
            val backup = BiliRoamingBackup.decode(bytes, catalog)
            planRecords(
                source = backup.source,
                sourceCatalogVersion = currentCatalogVersion,
                sourceComplete = false,
                current = current,
                migrationRun = MigrationRun.Success(backup.records, emptyMap(), emptyList())
            )
        } else {
            plan(SettingsBackupCodec.decode(bytes), current)
        }

    fun plan(source: SettingsBackupDocument, current: SettingsSnapshot): ImportPlan {
        require(source.productId == SettingsCatalog.PRODUCT_ID) { "Wrong product" }
        require(source.scope.id == SettingsCatalog.SCOPE_ID) { "Wrong backup scope" }
        return planRecords(
            source = ImportSource.Bil(source),
            sourceCatalogVersion = source.catalogVersion,
            sourceComplete = source.scope.complete,
            current = current,
            migrationRun = migrations.migrate(source.catalogVersion, currentCatalogVersion, source.settings)
        )
    }

    private fun planRecords(
        source: ImportSource,
        sourceCatalogVersion: Int,
        sourceComplete: Boolean,
        current: SettingsSnapshot,
        migrationRun: MigrationRun
    ): ImportPlan {
        require(catalog.map(SettingSpec::id).toSet() == current.values.keys) {
            "Current settings snapshot does not match catalog"
        }

        if (migrationRun is MigrationRun.Unsupported) {
            return ImportPlan(
                source = source,
                entries = emptyList(),
                currentFingerprint = SettingsFingerprint.create(current, catalog),
                blockers = setOf(migrationRun.blocker)
            )
        }
        migrationRun as MigrationRun.Success

        val entries = mutableListOf<ImportPlanEntry>()
        val consumed = hashSetOf<BackupSetting>()
        val recordsById = migrationRun.records.groupBy(BackupSetting::id)
        catalog.forEach { spec ->
            val currentValue = requireNotNull(current[spec.id])
            val candidates = recordsById[spec.id].orEmpty()
            if (candidates.size > 1) {
                consumed += candidates
                entries += ImportPlanEntry(
                    id = spec.id,
                    spec = spec,
                    status = ImportStatus.CONFLICT,
                    source = null,
                    current = currentValue,
                    proposed = null,
                    willWrite = false,
                    reason = ImportReason.MULTIPLE_SOURCE_RECORDS
                )
                return@forEach
            }
            val record = candidates.singleOrNull()
            if (record == null) {
                val status: ImportStatus
                val reason: ImportReason
                when {
                    sourceCatalogVersion < spec.introducedCatalogVersion -> {
                        status = ImportStatus.NEW_IN_CURRENT
                        reason = ImportReason.INTRODUCED_AFTER_BACKUP
                    }
                    !sourceComplete -> {
                        status = ImportStatus.SOURCE_DEFAULT_SKIPPED
                        reason = ImportReason.PARTIAL_BACKUP_OMISSION
                    }
                    else -> {
                        status = ImportStatus.MISSING_FROM_SOURCE
                        reason = ImportReason.COMPLETE_BACKUP_MISSING_RECORD
                    }
                }
                entries += ImportPlanEntry(
                    id = spec.id,
                    spec = spec,
                    status = status,
                    source = null,
                    current = currentValue,
                    proposed = null,
                    willWrite = false,
                    reason = reason
                )
                return@forEach
            }
            consumed += record
            entries += planKnownRecord(
                spec = spec,
                record = record,
                current = currentValue,
                migrationNotes = migrationRun.notesByResultId[spec.id].orEmpty()
            )
        }

        migrationRun.records.filterNot(consumed::contains).forEach { record ->
            val fromNewer = sourceCatalogVersion > currentCatalogVersion &&
                !migrations.isRemoved(record.id, currentCatalogVersion)
            entries += ImportPlanEntry(
                id = record.id,
                spec = null,
                status = if (fromNewer) ImportStatus.UNKNOWN_FROM_NEWER else ImportStatus.REMOVED,
                source = record,
                current = null,
                proposed = null,
                willWrite = false,
                reason = if (fromNewer) {
                    ImportReason.CREATED_BY_NEWER_VERSION
                } else {
                    ImportReason.REMOVED_FROM_CURRENT
                }
            )
        }

        return ImportPlan(
            source = source,
            entries = enforceRelationalConstraints(entries, current),
            currentFingerprint = SettingsFingerprint.create(current, catalog),
            migrationWarnings = migrationRun.warnings
        )
    }

    /**
     * 单项类型/范围校验之后，再验证需要原子理解的设置关系。
     *
     * 只否决会把当前状态推进到非法组合的写入项；未写入的当前值和省略项保持原预览状态。
     */
    private fun enforceRelationalConstraints(
        entries: List<ImportPlanEntry>,
        current: SettingsSnapshot
    ): List<ImportPlanEntry> {
        fun effectiveInt(id: String): Int? {
            val entry = entries.firstOrNull { it.id == id }
            val value = if (entry?.willWrite == true) entry.proposed else current[id]?.value
            return (value as? SettingValue.IntValue)?.value
        }

        fun rejectReversed(minId: String, maxId: String, source: List<ImportPlanEntry>): List<ImportPlanEntry> {
            if (!catalog.any { it.id == minId } || !catalog.any { it.id == maxId }) return source
            val minimum = effectiveInt(minId) ?: return source
            val maximum = effectiveInt(maxId) ?: return source
            if (minimum <= 0 || maximum <= 0 || minimum <= maximum) return source
            val pair = setOf(minId, maxId)
            return source.map { entry ->
                if (entry.id !in pair || !entry.willWrite) return@map entry
                entry.copy(
                    status = ImportStatus.INVALID_VALUE,
                    proposed = null,
                    willWrite = false,
                    reason = ImportReason.TYPE_OR_RANGE_INVALID
                )
            }
        }

        return rejectReversed(
            SettingsCatalog.ID_RECOMMEND_VIDEO_MIN_PLAY_COUNT,
            SettingsCatalog.ID_RECOMMEND_VIDEO_MAX_PLAY_COUNT,
            rejectReversed(
                SettingsCatalog.ID_RECOMMEND_VIDEO_MIN_DURATION,
                SettingsCatalog.ID_RECOMMEND_VIDEO_MAX_DURATION,
                entries
            )
        )
    }

    private fun planKnownRecord(
        spec: SettingSpec,
        record: BackupSetting,
        current: StoredSetting,
        migrationNotes: List<String>
    ): ImportPlanEntry {
        if (record.valueVersion > spec.valueVersion) {
            return entry(spec, record, current, ImportStatus.UNKNOWN_FROM_NEWER, ImportReason.VALUE_VERSION_NEWER)
        }
        if (record.valueVersion < spec.valueVersion) {
            return entry(spec, record, current, ImportStatus.MANUAL_REQUIRED, ImportReason.VALUE_MIGRATION_MISSING)
        }
        if (!spec.type.accepts(record.value) || !spec.accepts(record.value)) {
            return entry(spec, record, current, ImportStatus.INVALID_VALUE, ImportReason.TYPE_OR_RANGE_INVALID)
        }
        if (!record.explicit) {
            return entry(
                spec,
                record,
                current,
                ImportStatus.SOURCE_DEFAULT_SKIPPED,
                ImportReason.SOURCE_WAS_IMPLICIT_DEFAULT
            )
        }
        if (spec.restorePolicy == RestorePolicy.MANUAL) {
            return entry(spec, record, current, ImportStatus.MANUAL_REQUIRED, ImportReason.RESTORE_POLICY_MANUAL)
        }
        if (current.explicit && current.value == record.value) {
            return entry(spec, record, current, ImportStatus.UNCHANGED, ImportReason.ALREADY_EXPLICIT_AND_EQUAL)
        }
        val wasMigrated = migrationNotes.isNotEmpty()
        return ImportPlanEntry(
            id = spec.id,
            spec = spec,
            status = if (wasMigrated) ImportStatus.MIGRATED else ImportStatus.EXACT,
            source = record,
            current = current,
            proposed = record.value,
            willWrite = true,
            reason = if (wasMigrated) ImportReason.SAFE_AFTER_MIGRATION else ImportReason.SAFE_EXACT_MATCH,
            migrationNotes = migrationNotes
        )
    }

    private fun entry(
        spec: SettingSpec,
        source: BackupSetting,
        current: StoredSetting,
        status: ImportStatus,
        reason: ImportReason
    ) = ImportPlanEntry(
        id = spec.id,
        spec = spec,
        status = status,
        source = source,
        current = current,
        proposed = null,
        willWrite = false,
        reason = reason
    )
}

internal object SettingsFingerprint {
    fun create(snapshot: SettingsSnapshot, catalog: List<SettingSpec> = SettingsCatalog.specs): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            catalog.sortedBy(SettingSpec::id).forEach { spec ->
                val stored = requireNotNull(snapshot[spec.id])
                output.writeString(spec.id)
                output.writeBoolean(stored.explicit)
                when (val value = stored.value) {
                    is SettingValue.Bool -> {
                        output.writeByte(1)
                        output.writeBoolean(value.value)
                    }
                    is SettingValue.IntValue -> {
                        output.writeByte(2)
                        output.writeInt(value.value)
                    }
                    is SettingValue.Text -> {
                        output.writeByte(3)
                        output.writeString(value.value)
                    }
                }
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
        val alphabet = "0123456789abcdef"
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(alphabet[value ushr 4])
                append(alphabet[value and 0x0f])
            }
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        // Fingerprint is process-internal: write exact UTF-16 code units so malformed legacy
        // strings cannot collapse through UTF-8 replacement-character encoding.
        writeInt(value.length)
        value.forEach { character -> writeChar(character.code) }
    }
}
