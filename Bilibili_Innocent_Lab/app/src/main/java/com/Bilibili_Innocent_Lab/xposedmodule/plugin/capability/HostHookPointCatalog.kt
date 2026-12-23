// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginProcessScope
import java.util.Collections

internal enum class HookPointExportStatus {
    PUBLIC,
    NOT_EXPORTABLE
}

internal enum class HookPointWriterPolicy {
    READ_ONLY,
    SINGLE_WRITER,
    ORDERED_CHAIN
}

internal enum class HookPointMemberKind {
    METHOD,
    CONSTRUCTOR
}

internal data class HostHookPointSpec(
    val pointId: String,
    val family: PointFamily? = null,
    val directLocatorId: String? = null,
    val processes: Set<PluginProcessScope> = setOf(PluginProcessScope.MAIN),
    val memberKind: HookPointMemberKind = HookPointMemberKind.METHOD,
    val allowedModes: Set<PluginCapabilityAccessMode> = setOf(PluginCapabilityAccessMode.OBSERVE),
    val dataSchema: String,
    val writerPolicy: HookPointWriterPolicy = HookPointWriterPolicy.READ_ONLY,
    val exportStatus: HookPointExportStatus = HookPointExportStatus.PUBLIC,
    val notExportableReason: String? = null
)

/**
 * 宿主物理 Hook 点目录：明确区分可公开导出点（family 映射 + direct locator）与
 * 永不可导出核心敏感边界（[HookPointExportStatus.NOT_EXPORTABLE]）。
 */
internal object HostHookPointCatalog {

    private val specs: List<HostHookPointSpec> = listOf(
        publicFamilyPoint("comment.low.bind", PointFamily.COMMENT_LOW, "comment.item.low"),
        publicFamilyPoint("comment.high.bind", PointFamily.COMMENT_HIGH, "comment.item.high"),
        publicFamilyPoint("comment.filter.apply", PointFamily.COMMENT_FILTER, "comment.filter.decision"),
        publicFamilyPoint("feed.recommend.card", PointFamily.HOME_RECOMMEND_FEED, "home.feed.card"),
        publicFamilyPoint("detail.relate.item", PointFamily.VIDEO_RELATE, "detail.relate.card"),
        publicFamilyPoint("home.tabs.filter", PointFamily.HOME_TABS, "home.tabs.spec"),
        publicFamilyPoint("home.top_bar.layout", PointFamily.HOME_TOP_BAR, "home.top_bar.spec"),
        publicFamilyPoint("home.bottom_bar.tab", PointFamily.BOTTOM_BAR, "home.bottom_bar.spec"),
        publicFamilyPoint("home.banner.bind", PointFamily.BANNER, "home.banner.spec"),
        publicFamilyPoint("home.components.render", PointFamily.HOME_COMPONENTS, "home.component.spec"),
        publicFamilyPoint("home.dynamic_tabs.list", PointFamily.DYNAMIC_TABS, "home.dynamic_tabs.spec"),
        publicFamilyPoint("home.story_feed.item", PointFamily.STORY_FEED, "home.story.item"),
        publicFamilyPoint("mine.components.item", PointFamily.MINE_COMPONENTS, "mine.component.spec"),
        publicFamilyPoint("mine.account.info", PointFamily.MINE_ACCOUNT_MINE, "mine.account.spec"),
        publicFamilyPoint("mine.vip.badge", PointFamily.MINE_VIP, "mine.vip.spec"),
        publicFamilyPoint("player.status_bar.render", PointFamily.PLAYER_STATUS_BAR, "player.status_bar.spec"),
        publicFamilyPoint("player.portrait.layout", PointFamily.PLAYER_PORTRAIT, "player.portrait.spec"),
        publicFamilyPoint("player.overlays.bind", PointFamily.PLAYER_INTERACTIVE_OVERLAYS, "player.overlays.spec"),
        publicFamilyPoint("splash.ads.load", PointFamily.SPLASH_ADS, "splash.ads.spec"),
        publicFamilyPoint("update.check.invoke", PointFamily.BLOCK_UPDATE, "update.check.response"),
        publicFamilyPoint("player.quality.select", PointFamily.PLAYER_QUALITY, "player.quality.qn"),
        publicFamilyPoint("player.pause_ad.show", PointFamily.PAUSE, "player.pause_ad.spec"),
        publicFamilyPoint("comment.purify.item", PointFamily.COMMENT_PURIFY, "comment.purify.spec"),
        publicFamilyPoint("comment.topology.tree", PointFamily.COMMENT_TOPOLOGY, "comment.topology.spec"),

        // Wire 与批处理窄接口点
        HostHookPointSpec(
            pointId = "danmaku.batch.filter",
            directLocatorId = "danmaku.batch.pipeline",
            allowedModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
            dataSchema = "bilab.danmaku.batch.v1",
            writerPolicy = HookPointWriterPolicy.ORDERED_CHAIN
        ),
        HostHookPointSpec(
            pointId = "wire.grpc.packet",
            directLocatorId = "kmp.grpc.wire.engine",
            allowedModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
            dataSchema = "bilab.wire.grpc.v1",
            writerPolicy = HookPointWriterPolicy.ORDERED_CHAIN
        ),

        // 媒体与双进程直接定位器
        HostHookPointSpec(
            pointId = "direct.audio_track.write",
            directLocatorId = "audio.track.pcm_write",
            processes = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
            allowedModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
            dataSchema = "bilab.audio.pcm.v1",
            writerPolicy = HookPointWriterPolicy.SINGLE_WRITER
        ),
        HostHookPointSpec(
            pointId = "direct.media_codec.render",
            directLocatorId = "media.codec.output_frame",
            processes = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
            allowedModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
            dataSchema = "bilab.video.codec.v1",
            writerPolicy = HookPointWriterPolicy.SINGLE_WRITER
        ),
        HostHookPointSpec(
            pointId = "direct.surface_view.frame",
            directLocatorId = "media.surface.attach",
            processes = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
            allowedModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
            dataSchema = "bilab.video.surface.v1",
            writerPolicy = HookPointWriterPolicy.SINGLE_WRITER
        ),

        // 显式不可导出敏感点（内部依赖入口与核心安全边界）
        nonExportable("mine.entry.anchor", PointFamily.MINE_ENTRY, "内部定位锚点仅作 MINE_COMPONENTS 依赖闭包，不向插件直接暴露"),
        nonExportable("core.terms.admission", null, "用户条款与 Admission 门禁禁止插件访问"),
        nonExportable("core.plugin.bootstrap", null, "插件装配与签名验真边界禁止插件访问"),
        nonExportable("core.plugin.revocation", null, "安全撤销与版本下限边界禁止插件访问"),
        nonExportable("core.credentials.vault", null, "凭据与 Agent 密钥通道禁止插件访问"),
        nonExportable("core.diagnostics.receipt", null, "宿主诊断与 HostReceipt 通道禁止插件访问")
    )

    private val byId: Map<String, HostHookPointSpec> =
        Collections.unmodifiableMap(specs.associateBy(HostHookPointSpec::pointId))

    fun spec(pointId: String): HostHookPointSpec? = byId[pointId]

    fun requireExportable(pointId: String): HostHookPointSpec {
        val spec = byId[pointId]
            ?: throw SecurityException("Unknown HookPoint '$pointId' rejected")
        if (spec.exportStatus != HookPointExportStatus.PUBLIC) {
            throw SecurityException("HookPoint '$pointId' is NOT_EXPORTABLE: ${spec.notExportableReason}")
        }
        return spec
    }

    fun allSpecs(): List<HostHookPointSpec> = Collections.unmodifiableList(specs)

    private fun publicFamilyPoint(
        pointId: String,
        family: PointFamily,
        dataSchema: String
    ): HostHookPointSpec = HostHookPointSpec(
        pointId = pointId,
        family = family,
        allowedModes = setOf(PluginCapabilityAccessMode.OBSERVE),
        dataSchema = dataSchema,
        writerPolicy = HookPointWriterPolicy.READ_ONLY,
        exportStatus = HookPointExportStatus.PUBLIC
    )

    private fun nonExportable(
        pointId: String,
        family: PointFamily?,
        reason: String
    ): HostHookPointSpec = HostHookPointSpec(
        pointId = pointId,
        family = family,
        allowedModes = emptySet(),
        dataSchema = "forbidden",
        writerPolicy = HookPointWriterPolicy.READ_ONLY,
        exportStatus = HookPointExportStatus.NOT_EXPORTABLE,
        notExportableReason = reason
    )
}
