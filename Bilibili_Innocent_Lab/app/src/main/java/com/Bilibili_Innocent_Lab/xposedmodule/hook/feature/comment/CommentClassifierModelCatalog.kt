package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Locale
import kotlin.math.ln

internal data class InstalledCommentModelRecord(
    val id: String,
    val sizeBytes: Long,
    val sha256: String,
    val displayName: String,
    val formatHint: String,
    val repoId: String = "",
    val versionTag: String = "",
    val roleHint: String = "",
    val installedAtMs: Long = 0L
)

internal enum class CommentModelRepo(
    val id: String,
    val displayName: String,
    val ownerRepo: String,
    val releaseApiUrl: String,
    val releaseDownloadPrefix: String,
    val assetPrefix: String
) {
    OJINJIN_NET(
        id = "ojinjinnet",
        displayName = "OjinjinNet",
        ownerRepo = "LiJiaHua1024/OjinjinNet",
        releaseApiUrl = "https://api.github.com/repos/LiJiaHua1024/OjinjinNet/releases?per_page=20",
        releaseDownloadPrefix = "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/",
        assetPrefix = "ojinjinnet-"
    ),
    MEGUVIZ_CAC(
        id = "meguvizcac",
        displayName = "MeguvizCAC",
        ownerRepo = "jichuo1/MeguvizCAC",
        releaseApiUrl = "https://api.github.com/repos/jichuo1/MeguvizCAC/releases?per_page=20",
        releaseDownloadPrefix = "https://github.com/jichuo1/MeguvizCAC/releases/download/",
        assetPrefix = "meguvizcac-"
    );

    val profileRawUrl: String
        get() = "https://raw.githubusercontent.com/$ownerRepo/HEAD/bil_models.json"

    fun profileSources(): List<String> = listOf(
        profileRawUrl,
        "https://gh-proxy.com/$profileRawUrl"
    )

    companion object {
        fun fromId(raw: String?): CommentModelRepo? = entries.firstOrNull { it.id == raw?.trim() }
    }
}

internal enum class OfficialCommentModelFamily(val id: String) {
    OJINJIN_NET("ojinjin"),
    MEGUVIZ_CAC_V03("cac_v03"),
    MEGUVIZ_CAC_V02("cac_v02");

    companion object {
        fun fromId(raw: String?): OfficialCommentModelFamily =
            entries.firstOrNull { it.id == raw?.trim() } ?: MEGUVIZ_CAC_V03
    }
}

internal enum class CommentModelRoleHint(val id: String) {
    OJINJIN_NANO("ojinjin_nano"),
    OJINJIN_LITE("ojinjin_lite"),
    OJINJIN_PRO("ojinjin_pro"),
    OJINJIN_STANDARD("ojinjin_standard"),
    OJINJIN_OTHER("ojinjin_other"),
    CAC("cac");

    companion object {
        fun fromId(raw: String?): CommentModelRoleHint? = entries.firstOrNull { it.id == raw?.trim() }
    }
}

/**
 * 由各模型仓库根目录 `bil_models.json` 提供的可选评测与介绍数据。
 * 所有条形图长度与指标均为单调正向映射（越长代表效果越好 / 速度越快），
 * 若仓库未提供该文件或未收录对应版本，则该字段为空，客户端不显示跑分条。
 */
internal data class CommentModelProfile(
    val title: String = "",
    val shortDescription: String = "",
    val catchRatePct: Double? = null,
    val falsePositivePct: Double? = null,
    val throughputPerSec: Double? = null,
    val mflops: Double? = null,
    val catchBar: Int? = null,
    val safeBar: Int? = null,
    val speedBar: Int? = null,
    val benchmarkNote: String = "",
    val extraNote: String = "",
    val updatedAt: String = ""
) {
    fun resolvedCatchBar(): Int? =
        catchBar?.coerceIn(0, 100) ?: catchRatePct?.coerceIn(0.0, 100.0)?.toInt()

    fun resolvedSafeBar(): Int? =
        safeBar?.coerceIn(0, 100)
            ?: falsePositivePct?.let { (100.0 - it.coerceIn(0.0, 100.0) * 6.0).coerceIn(5.0, 100.0).toInt() }

    /**
     * 速度进度条单调正向映射（越长 = 越快）：
     * 1. 若有当前手机本机实测吞吐量，优先按本机实测渲染；
     * 2. 否则若仓库提供显式 `bars.speed`，直接采纳；
     * 3. 否则使用硬件无关的 64-token `mflops`（计算量越小越快，条越长）；
     * 4. 最后兼容历史 `throughputPerSec` 字段。
     */
    fun resolvedSpeedBar(deviceThroughputPerSec: Double? = null): Int? {
        deviceThroughputPerSec?.takeIf { it > 0.0 }?.let { tps ->
            return (ln(1.0 + tps) / ln(1001.0) * 100.0).coerceIn(5.0, 100.0).toInt()
        }
        speedBar?.let { return it.coerceIn(0, 100) }
        mflops?.takeIf { it > 0.0 }?.let { ops ->
            val clamped = ops.coerceIn(5.0, 100_000.0)
            val ratio = 1.0 - ln(clamped / 5.0) / ln(100_000.0 / 5.0)
            return (ratio * 88.0 + 12.0).coerceIn(10.0, 100.0).toInt()
        }
        return throughputPerSec?.takeIf { it > 0.0 }
            ?.let { (ln(1.0 + it) / ln(1001.0) * 100.0).coerceIn(5.0, 100.0).toInt() }
    }

    val hasAnyBars: Boolean
        get() = resolvedCatchBar() != null || resolvedSafeBar() != null || resolvedSpeedBar() != null

    val hasMeaningfulData: Boolean
        get() = title.isNotBlank() || shortDescription.isNotBlank() || hasAnyBars ||
            catchRatePct != null || falsePositivePct != null ||
            throughputPerSec != null || mflops != null ||
            benchmarkNote.isNotBlank() || extraNote.isNotBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        if (title.isNotEmpty()) put("title", title)
        if (shortDescription.isNotEmpty()) put("shortDescription", shortDescription)
        catchRatePct?.let { put("catchRatePct", it) }
        falsePositivePct?.let { put("falsePositivePct", it) }
        throughputPerSec?.let { put("throughputPerSec", it) }
        mflops?.let { put("mflops", it) }
        if (catchBar != null || safeBar != null || speedBar != null) {
            put(
                "bars",
                JSONObject().apply {
                    catchBar?.let { put("catch", it) }
                    safeBar?.let { put("safe", it) }
                    speedBar?.let { put("speed", it) }
                }
            )
        }
        if (benchmarkNote.isNotEmpty()) put("benchmarkNote", benchmarkNote)
        if (extraNote.isNotEmpty()) put("extraNote", extraNote)
        if (updatedAt.isNotEmpty()) put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(
            obj: JSONObject,
            defaultBenchmarkNote: String = "",
            defaultUpdatedAt: String = ""
        ): CommentModelProfile? {
            val barsObj = obj.optJSONObject("bars")
            val catchPct = optPositiveOrZeroDouble(obj, "catchRatePct", "recallPct")
            val fprPct = optPositiveOrZeroDouble(obj, "falsePositivePct", "fprPct")
            val explicitTps = optPositiveOrZeroDouble(obj, "throughputPerSec", "commentsPerSec", "tps")
                ?.takeIf { it > 0.0 }
            val tps = explicitTps ?: optPositiveOrZeroDouble(obj, "latencyMs")
                ?.takeIf { it > 0.0 }
                ?.let { 1000.0 / it }
            val opsMflops = optPositiveOrZeroDouble(obj, "mflops", "flopsM")
                ?.takeIf { it > 0.0 }
                ?: optPositiveOrZeroDouble(obj, "gmacs")?.takeIf { it > 0.0 }?.let { it * 2000.0 }
            val profile = CommentModelProfile(
                title = obj.optString("title", "").trim(),
                shortDescription = obj.optString("shortDescription", "").trim()
                    .ifEmpty { obj.optString("description", "").trim() },
                catchRatePct = catchPct,
                falsePositivePct = fprPct,
                throughputPerSec = tps,
                mflops = opsMflops,
                catchBar = optIntNullable(barsObj, "catch")?.coerceIn(0, 100),
                safeBar = optIntNullable(barsObj, "safe")?.coerceIn(0, 100),
                speedBar = optIntNullable(barsObj, "speed")?.coerceIn(0, 100),
                benchmarkNote = obj.optString("benchmarkNote", "").trim().ifEmpty { defaultBenchmarkNote },
                extraNote = obj.optString("extraNote", "").trim(),
                updatedAt = obj.optString("updatedAt", "").trim().ifEmpty { defaultUpdatedAt }
            )
            return profile.takeIf { it.hasMeaningfulData }
        }

        private fun optPositiveOrZeroDouble(obj: JSONObject, vararg keys: String): Double? {
            for (k in keys) {
                if (obj.has(k) && !obj.isNull(k)) {
                    val v = obj.optDouble(k, Double.NaN)
                    if (!v.isNaN() && v.isFinite() && v >= 0.0) return v
                }
            }
            return null
        }

        private fun optIntNullable(obj: JSONObject?, key: String): Int? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            val v = obj.optDouble(key, Double.NaN)
            return if (!v.isNaN() && v.isFinite()) v.toInt() else null
        }
    }
}

internal data class OfficialCommentModelSpec(
    val id: String,
    val repo: CommentModelRepo,
    val versionTag: String,
    val family: OfficialCommentModelFamily,
    val roleHint: CommentModelRoleHint,
    val title: String,
    val subtitle: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val downloadUrl: String,
    val isLatestInRepo: Boolean = false,
    val publishedAt: String = "",
    val legacyId: String? = null,
    val profile: CommentModelProfile? = null
) {
    fun downloadSources(): List<String> = listOf(
        downloadUrl,
        "https://gh-proxy.com/$downloadUrl"
    )
}

internal data class ResolvedSelectionPlan(
    val modeId: String,
    val modelMappings: Map<String, String>,
    val missingSpecs: List<OfficialCommentModelSpec>
) {
    val isReady: Boolean get() = missingSpecs.isEmpty() && modelMappings.isNotEmpty()
}

/**
 * 评论 AI 检测模型官方清单与版本发现工具。
 *
 * - 支持从 `LiJiaHua1024/OjinjinNet` 与 `jichuo1/MeguvizCAC` GitHub Releases 动态发现全部版本（含新版与历史版）；
 * - 离线/冷启动回退内置已验证摘要清单，并与远端缓存持久化合并；
 * - 所有模型 ID 均限制为安全字母数字与下划线/连字符组合，杜绝路径穿越。
 */
internal object CommentClassifierModelCatalog {
    const val CUSTOM_LOCAL_MODEL_ID = "custom_local"
    val VALID_MODEL_ID_REGEX = Regex("[a-z0-9][a-z0-9_-]{0,95}")
    private val SHA256_REGEX = Regex("[0-9a-f]{64}")
    private val RELEASE_VERSION_TOKEN = Regex("^v?\\d+(\\.\\d+)+.*$")

    private val ALLOWED_RELEASE_URL_PREFIXES = CommentModelRepo.entries.map { it.releaseDownloadPrefix }

    private val LEGACY_TO_CANONICAL_ID: Map<String, String> = mapOf(
        "ojinjin_nano" to "ojinjinnet_v1_5_0_nano",
        "ojinjin_lite" to "ojinjinnet_v1_5_0_lite",
        "ojinjin_pro" to "ojinjinnet_v1_5_0_pro",
        "cac_v03_2x4_e192" to "meguvizcac_v0_3_0_loop_2x4_e192",
        "cac_v03_2x4_e128" to "meguvizcac_v0_3_0_loop_2x4_e128",
        "cac_v03_1x5_e128" to "meguvizcac_v0_3_0_loop_1x5_e128",
        "cac_v02" to "meguvizcac_v0_2_0"
    )
    private val CANONICAL_TO_LEGACY_ID: Map<String, String> =
        LEGACY_TO_CANONICAL_ID.entries.associate { (k, v) -> v to k }

    val BUILTIN_FALLBACK_MODELS: List<OfficialCommentModelSpec> = listOf(
        OfficialCommentModelSpec(
            id = "ojinjinnet_v1_5_0_nano",
            repo = CommentModelRepo.OJINJIN_NET,
            versionTag = "v1.5.0",
            family = OfficialCommentModelFamily.OJINJIN_NET,
            roleHint = CommentModelRoleHint.OJINJIN_NANO,
            title = "OjinjinNet v1.5.0 Nano",
            subtitle = "1.76 MB · OjinjinNet v1.5.0",
            fileName = "ojinjinnet-nano-int8-v1.5.0.zip",
            sizeBytes = 1_843_428L,
            sha256 = "b73645616ac40f12436d401505005bee4578c373faa7c5e6ae4a616cf6156fea",
            downloadUrl = "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.5.0/ojinjinnet-nano-int8-v1.5.0.zip",
            isLatestInRepo = true,
            legacyId = "ojinjin_nano"
        ),
        OfficialCommentModelSpec(
            id = "ojinjinnet_v1_5_0_lite",
            repo = CommentModelRepo.OJINJIN_NET,
            versionTag = "v1.5.0",
            family = OfficialCommentModelFamily.OJINJIN_NET,
            roleHint = CommentModelRoleHint.OJINJIN_LITE,
            title = "OjinjinNet v1.5.0 Lite",
            subtitle = "6.21 MB · OjinjinNet v1.5.0",
            fileName = "ojinjinnet-lite-int8-v1.5.0.zip",
            sizeBytes = 6_509_375L,
            sha256 = "4f209f9a646757f918ca31654cca53bab86bc547a8d438599483c7ff59ebd3c9",
            downloadUrl = "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.5.0/ojinjinnet-lite-int8-v1.5.0.zip",
            isLatestInRepo = true,
            legacyId = "ojinjin_lite"
        ),
        OfficialCommentModelSpec(
            id = "ojinjinnet_v1_5_0_pro",
            repo = CommentModelRepo.OJINJIN_NET,
            versionTag = "v1.5.0",
            family = OfficialCommentModelFamily.OJINJIN_NET,
            roleHint = CommentModelRoleHint.OJINJIN_PRO,
            title = "OjinjinNet v1.5.0 Pro",
            subtitle = "43.38 MB · OjinjinNet v1.5.0",
            fileName = "ojinjinnet-pro-int8-v1.5.0.zip",
            sizeBytes = 45_482_436L,
            sha256 = "c5aea093cb86d36d2bca2bcfee9701895ca2e373b688d2344f34607add6e7202",
            downloadUrl = "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.5.0/ojinjinnet-pro-int8-v1.5.0.zip",
            isLatestInRepo = true,
            legacyId = "ojinjin_pro"
        ),
        OfficialCommentModelSpec(
            id = "meguvizcac_v0_3_0_loop_2x4_e192",
            repo = CommentModelRepo.MEGUVIZ_CAC,
            versionTag = "v0.3.0",
            family = OfficialCommentModelFamily.MEGUVIZ_CAC_V03,
            roleHint = CommentModelRoleHint.CAC,
            title = "MeguvizCAC v0.3.0 (2x4-e192)",
            subtitle = "9.47 MB · MeguvizCAC v0.3.0",
            fileName = "meguvizcac-v0.3-loop-2x4-e192-int8.zip",
            sizeBytes = 9_931_485L,
            sha256 = "0c81dd68fa7ead21d3bc16441bbc189d033f9d28655926e0227ce039d1824a97",
            downloadUrl = "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-2x4-e192-int8.zip",
            isLatestInRepo = true,
            legacyId = "cac_v03_2x4_e192"
        ),
        OfficialCommentModelSpec(
            id = "meguvizcac_v0_3_0_loop_2x4_e128",
            repo = CommentModelRepo.MEGUVIZ_CAC,
            versionTag = "v0.3.0",
            family = OfficialCommentModelFamily.MEGUVIZ_CAC_V03,
            roleHint = CommentModelRoleHint.CAC,
            title = "MeguvizCAC v0.3.0 (2x4-e128)",
            subtitle = "8.51 MB · MeguvizCAC v0.3.0",
            fileName = "meguvizcac-v0.3-loop-2x4-e128-int8.zip",
            sizeBytes = 8_920_900L,
            sha256 = "368c0e3059d1710338e440889ca9376087997b85849edf565432bed122b05643",
            downloadUrl = "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-2x4-e128-int8.zip",
            isLatestInRepo = true,
            legacyId = "cac_v03_2x4_e128"
        ),
        OfficialCommentModelSpec(
            id = "meguvizcac_v0_3_0_loop_1x5_e128",
            repo = CommentModelRepo.MEGUVIZ_CAC,
            versionTag = "v0.3.0",
            family = OfficialCommentModelFamily.MEGUVIZ_CAC_V03,
            roleHint = CommentModelRoleHint.CAC,
            title = "MeguvizCAC v0.3.0 (1x5-e128)",
            subtitle = "6.52 MB · MeguvizCAC v0.3.0",
            fileName = "meguvizcac-v0.3-loop-1x5-e128-int8.zip",
            sizeBytes = 6_838_376L,
            sha256 = "5e3de785d6b40cf8b5f4ce22e46281936e3091d2ca5c5c29eb4ed70b1d5c9140",
            downloadUrl = "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-1x5-e128-int8.zip",
            isLatestInRepo = true,
            legacyId = "cac_v03_1x5_e128"
        ),
        OfficialCommentModelSpec(
            id = "meguvizcac_v0_2_0",
            repo = CommentModelRepo.MEGUVIZ_CAC,
            versionTag = "v0.2.0",
            family = OfficialCommentModelFamily.MEGUVIZ_CAC_V02,
            roleHint = CommentModelRoleHint.CAC,
            title = "MeguvizCAC v0.2.0",
            subtitle = "13.89 MB · MeguvizCAC v0.2.0",
            fileName = "meguvizcac-v0.2-int8.zip",
            sizeBytes = 14_563_981L,
            sha256 = "3619dd0b61104bcc6ef6dfe81d022e0d2c667714c57baf63956c6ca368d61bb6",
            downloadUrl = "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.2.0/meguvizcac-v0.2-int8.zip",
            isLatestInRepo = false,
            legacyId = "cac_v02"
        )
    )

    val OFFICIAL_MODELS: List<OfficialCommentModelSpec>
        get() = BUILTIN_FALLBACK_MODELS

    private val fallbackByIdOrLegacy: Map<String, OfficialCommentModelSpec> = buildMap {
        for (spec in BUILTIN_FALLBACK_MODELS) {
            put(spec.id, spec)
            spec.legacyId?.let { put(it, spec) }
        }
    }

    fun canonicalIdFor(id: String): String = LEGACY_TO_CANONICAL_ID[id] ?: id

    fun legacyAliasFor(id: String): String? = CANONICAL_TO_LEGACY_ID[id]

    fun findOfficial(modelId: String, catalog: List<OfficialCommentModelSpec> = BUILTIN_FALLBACK_MODELS): OfficialCommentModelSpec? {
        val canonical = canonicalIdFor(modelId)
        catalog.firstOrNull { it.id == modelId || it.id == canonical || it.legacyId == modelId }?.let { return it }
        return fallbackByIdOrLegacy[modelId] ?: fallbackByIdOrLegacy[canonical]
    }

    fun isValidModelId(modelId: String): Boolean {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty() || ".." in trimmed || '/' in trimmed || '\\' in trimmed) return false
        return trimmed == CUSTOM_LOCAL_MODEL_ID || VALID_MODEL_ID_REGEX.matches(trimmed)
    }

    fun isValidSha256(sha: String): Boolean = SHA256_REGEX.matches(sha.trim().lowercase(Locale.ROOT))

    fun isAllowedOfficialSourceUrl(rawUrl: String): Boolean {
        val targetUrl = stripSafeHttpsPrefix(rawUrl) ?: return false
        return ALLOWED_RELEASE_URL_PREFIXES.any { targetUrl.startsWith(it) }
    }

    fun isAllowedProfileSourceUrl(rawUrl: String): Boolean {
        val targetUrl = stripSafeHttpsPrefix(rawUrl) ?: return false
        return CommentModelRepo.entries.any { targetUrl == it.profileRawUrl }
    }

    private fun stripSafeHttpsPrefix(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        val parsed = runCatching { URL(trimmed) }.getOrNull() ?: return null
        if (!parsed.protocol.equals("https", ignoreCase = true) || parsed.userInfo != null) return null
        val targetUrl = if (trimmed.startsWith("https://gh-proxy.com/https://")) {
            trimmed.removePrefix("https://gh-proxy.com/")
        } else {
            trimmed
        }
        if (".." in targetUrl || '\\' in targetUrl) return null
        return targetUrl
    }

    fun parseRepoModelProfilesJson(rawJson: String?): Map<String, CommentModelProfile> {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty() || text == "{}") return emptyMap()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyMap()
        val defaultNote = root.optString("benchmarkNote", "").trim()
        val defaultUpdatedAt = root.optString("updatedAt", "").trim()
        val modelsObj = root.optJSONObject("models") ?: return emptyMap()
        val out = LinkedHashMap<String, CommentModelProfile>(modelsObj.length())
        val keys = modelsObj.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next().trim()
            if (rawKey.isEmpty()) continue
            val entryObj = modelsObj.optJSONObject(rawKey) ?: continue
            val parsed = CommentModelProfile.fromJson(entryObj, defaultNote, defaultUpdatedAt) ?: continue
            out[rawKey] = parsed
        }
        return out
    }

    fun applyProfiles(
        models: List<OfficialCommentModelSpec>,
        profilesByRepo: Map<CommentModelRepo, Map<String, CommentModelProfile>>
    ): List<OfficialCommentModelSpec> {
        if (profilesByRepo.isEmpty()) return models
        return models.map { spec ->
            val repoProfiles = profilesByRepo[spec.repo] ?: return@map spec
            val matched = repoProfiles[spec.id]
                ?: spec.legacyId?.let { repoProfiles[it] }
                ?: repoProfiles[spec.fileName]
            spec.copy(profile = matched)
        }
    }

    fun deriveModelId(repo: CommentModelRepo, versionTag: String, assetName: String): String {
        val normTag = sanitizeToken(versionTag)
        val stem = assetName.removeSuffix(".zip").lowercase(Locale.ROOT)
        val strippedPrefix = if (stem.startsWith(repo.assetPrefix)) {
            stem.removePrefix(repo.assetPrefix)
        } else {
            stem
        }
        val shortTagNoPatch = Regex("^(v?\\d+\\.\\d+)\\.\\d+$").matchEntire(versionTag.lowercase(Locale.ROOT))
            ?.groupValues?.getOrNull(1)
        val tokens = strippedPrefix.split('-').filter { token ->
            token.isNotBlank() &&
                token != "int8" &&
                token.lowercase(Locale.ROOT) != versionTag.lowercase(Locale.ROOT) &&
                token.lowercase(Locale.ROOT) != shortTagNoPatch &&
                !RELEASE_VERSION_TOKEN.matches(token)
        }.map(::sanitizeToken).filter { it.isNotEmpty() }
        val suffix = if (tokens.isEmpty()) "" else "_" + tokens.joinToString("_")
        return ("${repo.id}_$normTag$suffix").take(96)
    }

    private fun sanitizeToken(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')

    fun inferRoleHint(repo: CommentModelRepo, assetName: String): CommentModelRoleHint {
        if (repo == CommentModelRepo.MEGUVIZ_CAC) return CommentModelRoleHint.CAC
        val lower = assetName.lowercase(Locale.ROOT)
        return when {
            "-nano" in lower || "_nano" in lower -> CommentModelRoleHint.OJINJIN_NANO
            "-lite" in lower || "_lite" in lower -> CommentModelRoleHint.OJINJIN_LITE
            "-pro" in lower || "_pro" in lower -> CommentModelRoleHint.OJINJIN_PRO
            "-standard" in lower || "_standard" in lower -> CommentModelRoleHint.OJINJIN_STANDARD
            else -> CommentModelRoleHint.OJINJIN_OTHER
        }
    }

    fun inferFamily(repo: CommentModelRepo, versionTag: String, assetName: String): OfficialCommentModelFamily {
        if (repo == CommentModelRepo.OJINJIN_NET) return OfficialCommentModelFamily.OJINJIN_NET
        val lower = assetName.lowercase(Locale.ROOT)
        return if ("loop" in lower || compareVersionTagsDesc(versionTag, "v0.3.0") <= 0) {
            OfficialCommentModelFamily.MEGUVIZ_CAC_V03
        } else {
            OfficialCommentModelFamily.MEGUVIZ_CAC_V02
        }
    }

    fun compareVersionTagsDesc(a: String, b: String): Int {
        val pa = parseVersionParts(a)
        val pb = parseVersionParts(b)
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return vb.compareTo(va)
        }
        return b.compareTo(a, ignoreCase = true)
    }

    private fun parseVersionParts(tag: String): List<Int> {
        val clean = tag.trim().removePrefix("v").removePrefix("V")
        return clean.split('.', '-', '_')
            .mapNotNull { seg ->
                val digits = seg.takeWhile { it.isDigit() }
                digits.toIntOrNull()
            }
    }

    fun parseGitHubReleasesJson(
        repo: CommentModelRepo,
        rawJson: String,
        fallbackCatalog: List<OfficialCommentModelSpec> = BUILTIN_FALLBACK_MODELS
    ): List<OfficialCommentModelSpec> {
        val arr = JSONArray(rawJson.trim())
        val fallbackById = fallbackCatalog.associateBy { it.id }
        val collected = ArrayList<OfficialCommentModelSpec>()
        val validTags = LinkedHashSet<String>()

        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            val tag = rel.optString("tag_name", "").trim()
            if (tag.isEmpty()) continue
            val publishedAt = rel.optString("published_at", "").trim()
            val assets = rel.optJSONArray("assets") ?: continue
            var releaseAdded = false

            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                val assetName = asset.optString("name", "").trim()
                val lowerName = assetName.lowercase(Locale.ROOT)
                if (!lowerName.startsWith(repo.assetPrefix) || !lowerName.endsWith(".zip")) continue
                val sizeBytes = asset.optLong("size", 0L)
                val downloadUrl = asset.optString("browser_download_url", "").trim()
                if (sizeBytes <= 0L || !isAllowedOfficialSourceUrl(downloadUrl)) continue

                val rawDigest = asset.optString("digest", "").trim()
                val apiSha = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                    rawDigest.substringAfter(':').trim().lowercase(Locale.ROOT)
                } else {
                    ""
                }.takeIf { isValidSha256(it) }.orEmpty()

                val id = deriveModelId(repo, tag, assetName)
                if (!isValidModelId(id)) continue

                val fallback = fallbackById[id]
                val roleHint = inferRoleHint(repo, assetName)
                val family = inferFamily(repo, tag, assetName)
                val sha = apiSha.ifEmpty { fallback?.sha256.orEmpty() }
                val title = buildDisplayTitle(repo, tag, assetName, roleHint)
                val subtitle = buildDisplaySubtitle(repo, tag, sizeBytes)

                collected += OfficialCommentModelSpec(
                    id = id,
                    repo = repo,
                    versionTag = tag,
                    family = family,
                    roleHint = roleHint,
                    title = title,
                    subtitle = subtitle,
                    fileName = assetName,
                    sizeBytes = sizeBytes,
                    sha256 = sha,
                    downloadUrl = downloadUrl,
                    isLatestInRepo = false,
                    publishedAt = publishedAt,
                    legacyId = fallback?.legacyId ?: CANONICAL_TO_LEGACY_ID[id]
                )
                releaseAdded = true
            }
            if (releaseAdded) {
                validTags += tag
            }
        }

        val newestTag = validTags.minWithOrNull { a, b -> compareVersionTagsDesc(a, b) }
        return collected
            .distinctBy { it.id }
            .map { spec -> spec.copy(isLatestInRepo = spec.versionTag == newestTag) }
            .sortedWith(catalogComparator)
    }

    private fun buildDisplayTitle(
        repo: CommentModelRepo,
        tag: String,
        assetName: String,
        roleHint: CommentModelRoleHint
    ): String {
        if (repo == CommentModelRepo.OJINJIN_NET) {
            val tier = when (roleHint) {
                CommentModelRoleHint.OJINJIN_PRO -> "Pro"
                CommentModelRoleHint.OJINJIN_LITE -> "Lite"
                CommentModelRoleHint.OJINJIN_NANO -> "Nano"
                CommentModelRoleHint.OJINJIN_STANDARD -> "Standard"
                CommentModelRoleHint.OJINJIN_OTHER, CommentModelRoleHint.CAC ->
                    assetName.removeSuffix(".zip").removePrefix(repo.assetPrefix)
            }
            return "${repo.displayName} $tag $tier"
        }
        val arch = assetName
            .removeSuffix(".zip")
            .removePrefix(repo.assetPrefix)
            .removeSuffix("-int8")
            .replace(Regex("^v?\\d+(?:\\.\\d+)+(?:-|$)"), "")
            .removePrefix("loop-")
            .trim('-')
        return if (arch.isBlank()) "${repo.displayName} $tag" else "${repo.displayName} $tag ($arch)"
    }

    private fun buildDisplaySubtitle(
        repo: CommentModelRepo,
        tag: String,
        sizeBytes: Long
    ): String {
        val mbText = String.format(Locale.US, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
        return "$mbText · ${repo.displayName} $tag"
    }

    private val catalogComparator = Comparator<OfficialCommentModelSpec> { a, b ->
        val latestCmp = b.isLatestInRepo.compareTo(a.isLatestInRepo)
        if (latestCmp != 0) return@Comparator latestCmp
        val repoCmp = a.repo.ordinal.compareTo(b.repo.ordinal)
        if (repoCmp != 0) return@Comparator repoCmp
        val verCmp = compareVersionTagsDesc(a.versionTag, b.versionTag)
        if (verCmp != 0) return@Comparator verCmp
        roleSortWeight(a.roleHint).compareTo(roleSortWeight(b.roleHint)).let { roleCmp ->
            if (roleCmp != 0) roleCmp else variantSortWeight(a).compareTo(variantSortWeight(b)).let { varCmp ->
                if (varCmp != 0) varCmp else a.id.compareTo(b.id)
            }
        }
    }

    private fun roleSortWeight(role: CommentModelRoleHint): Int = when (role) {
        CommentModelRoleHint.OJINJIN_PRO -> 0
        CommentModelRoleHint.OJINJIN_LITE -> 1
        CommentModelRoleHint.OJINJIN_NANO -> 2
        CommentModelRoleHint.OJINJIN_STANDARD -> 3
        CommentModelRoleHint.OJINJIN_OTHER -> 4
        CommentModelRoleHint.CAC -> 5
    }

    private fun variantSortWeight(spec: OfficialCommentModelSpec): Int {
        if (spec.repo != CommentModelRepo.MEGUVIZ_CAC) return 0
        val id = spec.id
        return when {
            "2x4_e192" in id -> 0
            "2x4_e128" in id -> 1
            "1x5_e128" in id -> 2
            else -> 3
        }
    }

    fun sortCatalog(items: List<OfficialCommentModelSpec>): List<OfficialCommentModelSpec> =
        items.distinctBy { it.id }.sortedWith(catalogComparator)

    /**
     * 合并多个仓库及离线兜底条目，确保同一仓库内由最新拉取结果决定 `isLatestInRepo`，
     * 其余未拉取到但内置已有的仓库条目保持兼容。
     */
    fun mergeCatalog(
        remoteModels: List<OfficialCommentModelSpec>,
        fallbackModels: List<OfficialCommentModelSpec> = BUILTIN_FALLBACK_MODELS
    ): List<OfficialCommentModelSpec> {
        if (remoteModels.isEmpty()) return sortCatalog(fallbackModels)
        val merged = LinkedHashMap<String, OfficialCommentModelSpec>()
        val coveredRepos = remoteModels.mapTo(HashSet()) { it.repo }
        for (spec in remoteModels) {
            merged[spec.id] = spec
        }
        for (spec in fallbackModels) {
            if (spec.repo !in coveredRepos && spec.id !in merged) {
                merged[spec.id] = spec
            }
        }
        val newestByRepo = merged.values
            .groupBy { it.repo }
            .mapValues { (_, list) -> list.minWithOrNull { x, y -> compareVersionTagsDesc(x.versionTag, y.versionTag) }?.versionTag }
        val existingProfileById = (fallbackModels + remoteModels)
            .mapNotNull { spec -> spec.profile?.let { spec.id to it } }
            .toMap()
        return merged.values
            .map { spec ->
                val latest = spec.versionTag == newestByRepo[spec.repo]
                val preservedProfile = spec.profile ?: existingProfileById[spec.id]
                spec.copy(
                    title = buildDisplayTitle(spec.repo, spec.versionTag, spec.fileName, spec.roleHint),
                    subtitle = buildDisplaySubtitle(spec.repo, spec.versionTag, spec.sizeBytes),
                    isLatestInRepo = latest,
                    profile = preservedProfile
                )
            }
            .sortedWith(catalogComparator)
    }

    fun encodeCatalogJson(items: List<OfficialCommentModelSpec>): String {
        val arr = JSONArray()
        for (spec in items) {
            arr.put(
                JSONObject().apply {
                    put("id", spec.id)
                    put("repo", spec.repo.id)
                    put("versionTag", spec.versionTag)
                    put("family", spec.family.id)
                    put("roleHint", spec.roleHint.id)
                    put("title", spec.title)
                    put("subtitle", spec.subtitle)
                    put("fileName", spec.fileName)
                    put("sizeBytes", spec.sizeBytes)
                    put("sha256", spec.sha256)
                    put("downloadUrl", spec.downloadUrl)
                    put("isLatestInRepo", spec.isLatestInRepo)
                    put("publishedAt", spec.publishedAt)
                    spec.legacyId?.let { put("legacyId", it) }
                    spec.profile?.let { put("profile", it.toJson()) }
                }
            )
        }
        return JSONObject().put("models", arr).toString()
    }

    fun decodeCatalogJson(rawJson: String?): List<OfficialCommentModelSpec> {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty() || text == "{}") return emptyList()
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val arr = obj.optJSONArray("models") ?: return emptyList()
        val out = ArrayList<OfficialCommentModelSpec>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id", "").trim()
            val repo = CommentModelRepo.fromId(item.optString("repo", "")) ?: continue
            val versionTag = item.optString("versionTag", "").trim()
            val downloadUrl = item.optString("downloadUrl", "").trim()
            val sizeBytes = item.optLong("sizeBytes", 0L)
            val sha = item.optString("sha256", "").trim().lowercase(Locale.ROOT)
            if (!isValidModelId(id) || versionTag.isEmpty() || sizeBytes <= 0L || !isAllowedOfficialSourceUrl(downloadUrl)) {
                continue
            }
            if (sha.isNotEmpty() && !isValidSha256(sha)) continue
            val fileName = item.optString("fileName", "").trim().ifEmpty { downloadUrl.substringAfterLast('/') }
            val family = OfficialCommentModelFamily.fromId(item.optString("family", ""))
            val roleHint = CommentModelRoleHint.fromId(item.optString("roleHint", "")) ?: inferRoleHint(repo, fileName)
            val profile = item.optJSONObject("profile")?.let { CommentModelProfile.fromJson(it) }
            out += OfficialCommentModelSpec(
                id = id,
                repo = repo,
                versionTag = versionTag,
                family = family,
                roleHint = roleHint,
                title = item.optString("title", id),
                subtitle = item.optString("subtitle", fileName),
                fileName = fileName,
                sizeBytes = sizeBytes,
                sha256 = sha,
                downloadUrl = downloadUrl,
                isLatestInRepo = item.optBoolean("isLatestInRepo", false),
                publishedAt = item.optString("publishedAt", ""),
                legacyId = item.optString("legacyId", "").trim().ifEmpty { CANONICAL_TO_LEGACY_ID[id] },
                profile = profile
            )
        }
        return sortCatalog(out)
    }

    /**
     * 将用户选择（如 `cascade` / `nano` / `lite` / `pro` / 具体版本 ID / `custom_local`）
     * 解析为宿主侧已安装模型 ID 映射及缺失清单。
     */
    fun resolveSelectionToInstalled(
        mode: OjinjinEngineMode,
        installedRecords: Map<String, InstalledCommentModelRecord>,
        catalog: List<OfficialCommentModelSpec> = BUILTIN_FALLBACK_MODELS
    ): ResolvedSelectionPlan {
        if (mode == OjinjinEngineMode.RULES_ONLY) {
            return ResolvedSelectionPlan(mode.id, emptyMap(), emptyList())
        }
        if (mode == OjinjinEngineMode.CUSTOM_LOCAL) {
            return if (CUSTOM_LOCAL_MODEL_ID in installedRecords) {
                ResolvedSelectionPlan(mode.id, mapOf(CUSTOM_LOCAL_MODEL_ID to CUSTOM_LOCAL_MODEL_ID), emptyList())
            } else {
                ResolvedSelectionPlan(mode.id, emptyMap(), emptyList())
            }
        }

        val sortedCatalog = sortCatalog(catalog)
        return when (mode.id) {
            OjinjinEngineMode.CASCADE.id -> {
                val nanoId = pickNewestInstalledByRole(CommentModelRoleHint.OJINJIN_NANO, "ojinjin_nano", installedRecords, sortedCatalog)
                val proId = pickNewestInstalledByRole(CommentModelRoleHint.OJINJIN_PRO, "ojinjin_pro", installedRecords, sortedCatalog)
                val mappings = LinkedHashMap<String, String>(2)
                val missing = ArrayList<OfficialCommentModelSpec>(2)
                if (nanoId != null) {
                    mappings["ojinjin_nano"] = nanoId
                } else {
                    findLatestOfficialByRole(CommentModelRoleHint.OJINJIN_NANO, sortedCatalog)?.let(missing::add)
                }
                if (proId != null) {
                    mappings["ojinjin_pro"] = proId
                } else {
                    findLatestOfficialByRole(CommentModelRoleHint.OJINJIN_PRO, sortedCatalog)?.let(missing::add)
                }
                ResolvedSelectionPlan(mode.id, mappings, missing)
            }
            OjinjinEngineMode.NANO.id -> resolveRoleOrFallback(mode.id, CommentModelRoleHint.OJINJIN_NANO, "ojinjin_nano", installedRecords, sortedCatalog)
            OjinjinEngineMode.LITE.id -> resolveRoleOrFallback(mode.id, CommentModelRoleHint.OJINJIN_LITE, "ojinjin_lite", installedRecords, sortedCatalog)
            OjinjinEngineMode.PRO.id -> resolveRoleOrFallback(mode.id, CommentModelRoleHint.OJINJIN_PRO, "ojinjin_pro", installedRecords, sortedCatalog)
            else -> {
                val matchedId = findInstalledIdForSelection(mode.id, installedRecords)
                if (matchedId != null) {
                    ResolvedSelectionPlan(mode.id, mapOf(mode.id to matchedId), emptyList())
                } else {
                    val missing = listOfNotNull(findOfficial(mode.id, sortedCatalog))
                    ResolvedSelectionPlan(mode.id, emptyMap(), missing)
                }
            }
        }
    }

    private fun resolveRoleOrFallback(
        slotKey: String,
        role: CommentModelRoleHint,
        legacySlotKey: String,
        installedRecords: Map<String, InstalledCommentModelRecord>,
        sortedCatalog: List<OfficialCommentModelSpec>
    ): ResolvedSelectionPlan {
        val picked = pickNewestInstalledByRole(role, legacySlotKey, installedRecords, sortedCatalog)
        return if (picked != null) {
            ResolvedSelectionPlan(slotKey, mapOf(legacySlotKey to picked), emptyList())
        } else {
            val missing = listOfNotNull(findLatestOfficialByRole(role, sortedCatalog))
            ResolvedSelectionPlan(slotKey, emptyMap(), missing)
        }
    }

    private fun pickNewestInstalledByRole(
        role: CommentModelRoleHint,
        legacySlotKey: String,
        installedRecords: Map<String, InstalledCommentModelRecord>,
        sortedCatalog: List<OfficialCommentModelSpec>
    ): String? {
        for (spec in sortedCatalog) {
            if (spec.roleHint == role) {
                findInstalledIdForSelection(spec.id, installedRecords)?.let { return it }
            }
        }
        val fromRecords = installedRecords.values
            .filter { it.roleHint == role.id || it.id.endsWith(role.id.removePrefix("ojinjin")) }
            .minWithOrNull { a, b -> compareVersionTagsDesc(a.versionTag, b.versionTag) }
        if (fromRecords != null) return fromRecords.id
        return if (legacySlotKey in installedRecords) legacySlotKey else null
    }

    private fun findLatestOfficialByRole(
        role: CommentModelRoleHint,
        sortedCatalog: List<OfficialCommentModelSpec>
    ): OfficialCommentModelSpec? = sortedCatalog.firstOrNull { it.roleHint == role }

    fun findInstalledIdForSelection(
        selectionId: String,
        installedRecords: Map<String, InstalledCommentModelRecord>
    ): String? {
        if (selectionId in installedRecords) return selectionId
        val canonical = canonicalIdFor(selectionId)
        if (canonical in installedRecords) return canonical
        val legacy = legacyAliasFor(selectionId) ?: legacyAliasFor(canonical)
        if (legacy != null && legacy in installedRecords) return legacy
        return null
    }

    fun missingModelsForMode(
        mode: OjinjinEngineMode,
        installedIds: Set<String>,
        catalog: List<OfficialCommentModelSpec> = BUILTIN_FALLBACK_MODELS
    ): List<OfficialCommentModelSpec> {
        val fakeRecords = installedIds.associateWith { id ->
            InstalledCommentModelRecord(id, 1L, "", id, "onnx")
        }
        return resolveSelectionToInstalled(mode, fakeRecords, catalog).missingSpecs
    }

    fun parseIndexJson(rawJson: String?): Map<String, InstalledCommentModelRecord> {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty() || text == "{}") return emptyMap()
        val obj = JSONObject(text)
        val arr = obj.optJSONArray("models") ?: return emptyMap()
        val out = LinkedHashMap<String, InstalledCommentModelRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val id = item.getString("id").trim()
            val sha = item.optString("sha256", "").trim().lowercase(Locale.ROOT)
            val size = item.getLong("sizeBytes")
            if (!isValidModelId(id) || size <= 0L) {
                continue
            }
            if (sha.isNotEmpty() && !isValidSha256(sha)) {
                continue
            }
            out[id] = InstalledCommentModelRecord(
                id = id,
                sizeBytes = size,
                sha256 = sha,
                displayName = item.optString("displayName", id),
                formatHint = item.optString("formatHint", "onnx"),
                repoId = item.optString("repoId", ""),
                versionTag = item.optString("versionTag", ""),
                roleHint = item.optString("roleHint", ""),
                installedAtMs = item.optLong("installedAtMs", 0L)
            )
        }
        return out
    }
}
