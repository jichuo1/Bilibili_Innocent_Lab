// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDiagnostic
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentFilterPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeRecommendFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HostIdentity
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineAccountMinePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.ParsedHostFingerprint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerQualityPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.SplashAdPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.SplitFileMeta
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.VideoRelatePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import java.io.File
import java.lang.reflect.Method
import java.security.MessageDigest

/** 宿主指纹与协议结构指纹构建/校验/重绑定器。 */
internal object ProtocolFingerprintBuilder {

    private val SPLITS_FINGERPRINT_SEGMENT = Regex("^splits=[0-9a-f]{16}$")
    private val CAMEL_BOUNDARY = Regex("([a-z0-9])([A-Z])")

    internal val PROTOCOL_FINGERPRINT_FAMILIES = listOf(
        PointFamily.HOME_RECOMMEND_FEED, PointFamily.VIDEO_RELATE, PointFamily.COMMENT_FILTER,
        PointFamily.PLAYER_QUALITY, PointFamily.SPLASH_ADS, PointFamily.MINE_ACCOUNT_MINE
    )

    internal data class ProtocolFingerprint(val value: String, val evidenceCount: Int, val liveResolvedCount: Int = 0) {
        fun toDiagnostic(plan: AdaptPlan): AdaptDiagnostic = AdaptDiagnostic(
            id = "protocol.structure",
            state = when {
                evidenceCount > 0 -> AdaptState.FOUND
                PROTOCOL_FINGERPRINT_FAMILIES.all(plan::needs) -> AdaptState.MISSING
                else -> AdaptState.NOT_APPLICABLE
            },
            detail = value
        )
    }

    private fun sha256Prefix(text: String, chars: Int): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(chars)

    internal fun buildHostFingerprint(
        versionCode: Long, versionName: String, baseLength: Long, baseLastModified: Long,
        splits: Collection<SplitFileMeta> = emptyList(), ruleVersion: Int = VersionAdapterContract.RULE_VERSION
    ): String {
        val parts = mutableListOf("tv.danmaku.bili", versionCode.toString(), versionName, baseLength.toString(), baseLastModified.toString())
        if (splits.isNotEmpty()) {
            val canonical = splits.sortedWith(compareBy<SplitFileMeta>({ it.name }, { it.length }, { it.lastModified }))
                .joinToString("\n") { "${it.name}:${it.length}:${it.lastModified}" }
            parts += "splits=${sha256Prefix(canonical, 16)}"
        }
        parts += ruleVersion.toString()
        return parts.joinToString("|")
    }

    internal fun parseHostFingerprint(fingerprint: String): ParsedHostFingerprint? {
        val p = fingerprint.split('|')
        if ((p.size != 6 && p.size != 7) || p[0] != "tv.danmaku.bili") return null
        val vc = p[1].toLongOrNull() ?: return null
        val len = p[3].toLongOrNull()?.takeIf { it > 0L } ?: return null
        val mtime = p[4].toLongOrNull()?.takeIf { it > 0L } ?: return null
        val splitsHash = if (p.size == 7) p[5].takeIf(SPLITS_FINGERPRINT_SEGMENT::matches)?.removePrefix("splits=") ?: return null else null
        val ruleVersion = p.last().toIntOrNull() ?: return null
        return ParsedHostFingerprint(p[0], vc, p[2], len, mtime, splitsHash, ruleVersion)
    }

    @Suppress("DEPRECATION")
    internal fun readHostIdentity(context: Context): HostIdentity = runCatching {
        val info = context.packageManager.getPackageInfo("tv.danmaku.bili", 0)
        val vc = info.versionCodeCompat
        val app = info.applicationInfo
        val base = File(app?.sourceDir?.takeIf(String::isNotBlank) ?: app?.publicSourceDir?.takeIf(String::isNotBlank).orEmpty())
        val rawSplits = app?.splitSourceDirs?.takeIf { it.isNotEmpty() } ?: app?.splitPublicSourceDirs.orEmpty()
        val splits = rawSplits.asSequence().filter { !it.isNullOrBlank() }.map { File(it).let { f -> SplitFileMeta(f.name, f.length(), f.lastModified()) } }.toList()
        HostIdentity(vc.toInt(), buildHostFingerprint(vc, info.versionName.orEmpty(), base.length(), base.lastModified(), splits))
    }.getOrElse {
        val vc = AdaptCacheStore.biliVersionCode(context)
        HostIdentity(vc, "tv.danmaku.bili|$vc|rules=${VersionAdapterContract.RULE_VERSION}")
    }

    internal fun buildHostFingerprint(context: Context): String = readHostIdentity(context).fingerprint

    internal fun resolveProtocolMethod(loader: ClassLoader, point: HookPoint): Method? {
        val owner = loader.cls(point.className) ?: return null
        return Lookup.methods(owner, includeSuperclasses = true, makeAccessible = true) { m ->
            m.name == point.methodName && point.paramClassNames?.let { m.parameterTypes.map(Class<*>::getName) == it } != false
        }.distinctBy(Method::toGenericString).singleOrNull()
    }

    internal fun buildProtocolStructureFingerprint(
        loader: ClassLoader, home: HomeRecommendFeedPoints?, relate: VideoRelatePoints?,
        comment: CommentFilterPoints?, quality: PlayerQualityPoints?, splash: SplashAdPoints?, mine: MineAccountMinePoints?
    ): ProtocolFingerprint {
        val descriptors = linkedSetOf<String>()
        var liveResolved = 0
        fun add(label: String, point: HookPoint?) {
            val m = point?.let { resolveProtocolMethod(loader, it) } ?: return
            liveResolved++
            val fieldNo = m.protobufFieldNumberOrNull()?.let { "@field=$it" }.orEmpty()
            descriptors += "$label:${m.declaringClass.name}#${m.name}(${m.parameterTypes.joinToString(",") { it.name }})->${m.returnType.name}$fieldNo"
        }
        fun addIndexed(prefix: String, list: List<HookPoint>) = list.forEachIndexed { i, p -> add("$prefix.$i", p) }
        fun addSteps(prefix: String, lists: List<List<HookPoint>>) = lists.forEachIndexed { ci, s -> s.forEachIndexed { si, p -> add("$prefix.$ci.$si", p) } }

        home?.let { p ->
            addIndexed("home.response", p.responseItemGetters)
            add("home.holder", p.holderTypeGetter); add("home.biz", p.bizTypeGetter); add("home.ad_info", p.adInfoGetter)
            add("home.card_type", p.cardTypeGetter); add("home.card_goto", p.cardGotoGetter); add("home.goto", p.goToGetter)
            add("home.uri", p.uriGetter); add("home.param", p.paramGetter); add("home.player_args", p.playerArgsGetter)
            add("home.duration", p.playerArgsDurationGetter); add("home.intent_handler", p.intentHandlerOnCreate)
            if (!p.playerArgsDurationField.isNullOrBlank()) descriptors += "home.duration_field:${p.playerArgsDurationField}"
        }
        relate?.let { p ->
            addIndexed("relate.response", p.responseItemGetters); addIndexed("relate.case", p.cardCaseGetters)
            addIndexed("relate.goto", p.gotoGetters); addIndexed("relate.type", p.cardTypeGetters)
            addIndexed("relate.relate_type", p.relateCardTypeGetters); addIndexed("relate.source_type", p.fromSourceTypeGetters)
            p.fromSourceTypeChains.forEachIndexed { i, c -> add("relate.source_type_chain.$i.container", c.itemGetter); add("relate.source_type_chain.$i.value", c.sourceTypeGetter) }
            addIndexed("relate.relate_type_value", p.relateCardTypeValueGetters); addIndexed("relate.duration", p.directDurationGetters)
            p.durationChains.forEachIndexed { i, c -> add("relate.chain.$i.container", c.itemGetter); add("relate.chain.$i.duration", c.durationGetter) }
            addSteps("relate.reason", p.reasonChains.map { it.steps })
            addSteps("relate.commercial", p.commercialEvidenceChains.map { it.steps })
            addSteps("relate.publish_text", p.publishTextChains.map { it.steps })
            p.detailRelateService?.let { s -> add("relate.service.factory", s.componentFactory); add("relate.service.type", s.typeGetter); add("relate.service.title", s.titleGetter) }
        }
        comment?.let { p ->
            addIndexed("comment.list", p.replyListGetters)
            add("comment.content", p.contentGetter); add("comment.message", p.messageGetter); add("comment.member", p.memberGetter)
            add("comment.level", p.levelGetter); add("comment.member_v2", p.memberV2Getter); add("comment.member_v2_basic", p.memberV2BasicGetter)
            add("comment.member_v2_level", p.memberV2LevelGetter); add("comment.at_count", p.atNameCountGetter); add("comment.at_map", p.atNameMapGetter)
            add("comment.member_name", p.memberNameGetter); add("comment.member_mid", p.memberMidGetter)
            add("comment.member_v2_name", p.memberV2NameGetter); add("comment.member_v2_mid", p.memberV2MidGetter)
            addIndexed("comment.top", p.topReplyGetters)
        }
        splash?.let { p ->
            addIndexed("splash.list", p.listGetters)
            p.itemSignalGetters.forEachIndexed { i, s -> add("splash.${s.role}.$i", s.getter) }
        }
        quality?.capabilitySignals.orEmpty().sorted().forEach { descriptors += "player.capability:$it" }
        add("player.default", quality?.defaultQualityMethod)
        quality?.story?.let { s ->
            descriptors += "story.preference:${s.preferenceClassName}:service-field=${s.serviceFieldName}"
            add("story.manual", s.manualMethod); add("story.create", s.ownerOnCreate); add("story.release", s.ownerRelease)
            add("story.destroy", s.ownerOnDestroy); add("story.integer", s.integerDefaultMethod); add("story.policy", s.policyMethod)
            add("story.resource", s.resourceSelectionMethod); add("story.match", s.matchPreferenceMethod)
        }
        mine?.let { descriptors += "mine.account:${it.accountMineClass}:section=${it.sectionListV2Field}:builders=${it.buildMethods.size}" }
        val digest = sha256Prefix(descriptors.sorted().joinToString("\n"), 24)
        return ProtocolFingerprint("protocol-v1:${descriptors.size}:$digest", descriptors.size, liveResolved)
    }

    internal fun verifyProtocolFingerprint(loader: ClassLoader, previous: AdaptResult): String? {
        val computed = buildProtocolStructureFingerprint(
            loader, previous.homeRecommendFeed, previous.videoRelate, previous.commentFilter, previous.playerQuality, previous.splashAds, previous.mineAccountMine
        )
        if (computed.evidenceCount <= 0) return null
        var liveVerified = computed.liveResolvedCount
        previous.mineAccountMine?.let { mine ->
            var cur: Class<*>? = loader.cls(mine.accountMineClass) ?: return null
            var hasSection = false
            while (cur != null && !hasSection) {
                hasSection = Lookup.declaredFields(cur, true) { !it.isStatic && it.name == mine.sectionListV2Field }.isNotEmpty()
                cur = cur.superclass
            }
            if (!hasSection || mine.buildMethods.any { resolveProtocolMethod(loader, it) == null }) return null
            liveVerified++
        }
        return computed.value.takeIf { liveVerified > 0 }
    }

    internal fun rebindRepackedCache(
        previous: AdaptResult, identity: HostIdentity, resetTimestamp: Long, actualDex: String?, actualProtocol: String?
    ): AdaptResult? {
        if (previous.hostFingerprint == identity.fingerprint || previous.ts < resetTimestamp.coerceAtLeast(0L) ||
            identity.versionCode <= 0 || previous.biliVersionCode != identity.versionCode ||
            !AdaptResultValidator.isUsableWith(previous, previous.hostFingerprint)) return null
        val prev = parseHostFingerprint(previous.hostFingerprint) ?: return null
        val curr = parseHostFingerprint(identity.fingerprint) ?: return null
        if (prev.versionCode != identity.versionCode.toLong() || curr.versionCode != identity.versionCode.toLong() ||
            prev.versionName != curr.versionName || prev.ruleVersion != VersionAdapterContract.RULE_VERSION ||
            curr.ruleVersion != VersionAdapterContract.RULE_VERSION) return null
        if (actualDex == null || !actualDex.matches(AdaptResultValidator.DEX_SOURCE_FINGERPRINT_PATTERN) || previous.dexSourceFingerprint != actualDex) return null
        if (actualProtocol == null || !actualProtocol.matches(AdaptResultValidator.REBIND_PROTOCOL_FINGERPRINT_PATTERN) || previous.protocolFingerprint != actualProtocol) return null
        return previous.copy(hostFingerprint = identity.fingerprint)
    }

    private fun Method.protobufFieldNumberOrNull(): Int? {
        val stem = name.removePrefix("get").removePrefix("is").takeIf(String::isNotBlank) ?: return null
        val snake = stem.replace(CAMEL_BOUNDARY, "$1_$2").uppercase()
        val candidates = linkedSetOf("${snake}_FIELD_NUMBER", "${snake.removeSuffix("_LIST")}_FIELD_NUMBER",
            "${snake.removeSuffix("_MAP")}_FIELD_NUMBER", "${snake.removeSuffix("_VALUE")}_FIELD_NUMBER")
        return declaringClass.fields.firstNotNullOfOrNull { f ->
            if (f.name in candidates && f.type == INT) runCatching { f.getInt(null) }.getOrNull() else null
        }
    }
}
