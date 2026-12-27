// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog

import java.util.Collections

/** 主功能对插件冲突/暂停请求的响应边界。 */
internal enum class FeatureSuspensionMode {
    /** 已验证且显式试点的高内聚热开关：仅门控过滤/显示效果，不关闭底层扫描或基础设施。 */
    HOT_GATE,

    /** 构造期一次性接线的功能或带复杂会话状态的功能，只能下次冷启动生效，禁止虚报即时暂停。 */
    COLD_ONLY,

    /** 安全、条款、授权、诊断、隐私与凭据红线，严禁任何插件暂停或干预。 */
    FORBIDDEN
}

/** 主功能所使用的宿主定位点来源分类，供基线追踪与后续共享调度使用。 */
internal enum class FeatureLocatorOrigin {
    POINT_FAMILY,
    OUTSIDE_PLAN,
    DIRECT_LOCATOR,
    MIXED
}

internal data class CoreFeatureConflictSpec(
    val featureId: String,
    val domainKey: String,
    val mode: FeatureSuspensionMode,
    val locatorOrigin: FeatureLocatorOrigin,
    val familyKeys: Set<String> = emptySet(),
    val note: String = "",
    val takeoverCapabilityId: String? = null
)

/**
 * 核心主功能的热/冷暂停边界与禁止干预目录（Wave 0 冻结基线）。
 *
 * 后续 Wave 7 冲突仲裁器仅允许按公开 [featureId] 引用此处登记的项，禁止通配符或原始配置键写入。
 */
internal object CoreFeatureConflictCatalog {
    const val COMMENT_AI_RULE = "comment.ai_rule"
    const val COMMENT_CLASSIFIER_CAPABILITY = "host.comment.classifier_runtime"
    const val COMMENT_CLASSIFIER_PLUGIN_ID = "com.bilab.plugin.comment.classifier"

    private val specs: List<CoreFeatureConflictSpec> = listOf(
        // 首批 3 个经过边界评估的 HOT_GATE 试点
        CoreFeatureConflictSpec(
            featureId = "free_copy.comment",
            domainKey = "comment",
            mode = FeatureSuspensionMode.HOT_GATE,
            locatorOrigin = FeatureLocatorOrigin.MIXED,
            familyKeys = setOf("low", "high"),
            note = "首批 HOT_GATE 试点：仅控制运行期拦截态，保留定位点与扫描基础设施"
        ),
        CoreFeatureConflictSpec(
            featureId = "free_copy.description",
            domainKey = "comment",
            mode = FeatureSuspensionMode.HOT_GATE,
            locatorOrigin = FeatureLocatorOrigin.MIXED,
            familyKeys = setOf("low", "high"),
            note = "首批 HOT_GATE 试点：与评论自由复制共享运行期开关门控"
        ),
        CoreFeatureConflictSpec(
            featureId = "danmaku.vip_gradient_purify",
            domainKey = "kmp_wire",
            mode = FeatureSuspensionMode.HOT_GATE,
            locatorOrigin = FeatureLocatorOrigin.MIXED,
            note = "首批 HOT_GATE 试点：仅门控会员渐变彩色弹幕净化输出，不关闭共享弹幕批次管道"
        ),

        // FORBIDDEN：安全、条款、授权、诊断、凭据与隐私底线（永不可暂停或关闭）
        CoreFeatureConflictSpec(
            featureId = "core.terms_admission",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "用户条款与 Admission 门禁不可暂停"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.publication_authority",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "权威配置发布身份不可干预"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.plugin_signature_digest",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "插件签名、index digest 与防篡改校验不可暂停"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.plugin_revocation",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "热撤销、tombstone 与反回放版本下限不可清除或暂停"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.plugin_management",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "其他插件管理状态不可干预"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.diagnostics_and_ledger",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "宿主诊断、存活监测与 BootLedger 崩环保护不可暂停"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.credentials_and_agent_bridge",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.DIRECT_LOCATOR,
            note = "AI 凭据与 Agent 安全边界不可暂停"
        ),
        CoreFeatureConflictSpec(
            featureId = "core.privacy_security_defaults",
            domainKey = "privacy_compat",
            mode = FeatureSuspensionMode.FORBIDDEN,
            locatorOrigin = FeatureLocatorOrigin.OUTSIDE_PLAN,
            note = "隐私通道与无痕安全基线保护不可关闭"
        ),

        // COLD_ONLY：构造期接线或强状态耦合功能
        CoreFeatureConflictSpec("update.block", "update", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("block_update")),
        CoreFeatureConflictSpec("player.quality", "player_quality", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("player_quality")),
        CoreFeatureConflictSpec("player.speed", "player_speed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("player.sponsor_block", "player_speed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("player.paused_ad", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("pause")),
        CoreFeatureConflictSpec("player.portrait", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("player_portrait")),
        CoreFeatureConflictSpec("player.interactive_overlays", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("player_interactive_overlays")),
        CoreFeatureConflictSpec("player.pgc_auto_popup", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("pgc_auto_activity_popup")),
        CoreFeatureConflictSpec("player.status_bar", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("player_status_bar")),
        CoreFeatureConflictSpec("player.popup_promotion", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("media.audio_rescue", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.DIRECT_LOCATOR, note = "双进程 AudioTrack + ORT 会话需冷启动生效"),
        CoreFeatureConflictSpec("media.frame_interpolation", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.DIRECT_LOCATOR, note = "MediaCodec/QCOM/RIFE 插帧渲染链路需冷启动生效"),
        CoreFeatureConflictSpec("player.super_resolution", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.DIRECT_LOCATOR, note = "主播放器 GLES 3.0 超分渲染与 Surface 接管链路需冷启动生效"),
        CoreFeatureConflictSpec("player.auto_hdr", "player_ui", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.DIRECT_LOCATOR, note = "主播放器 10-bit PQ/HLG 自动 HDR 渲染层与 Surface 接管链路需冷启动生效"),
        CoreFeatureConflictSpec("comment.purify", "comment", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("comment_purify")),
        CoreFeatureConflictSpec(
            COMMENT_AI_RULE, "comment", FeatureSuspensionMode.HOT_GATE, FeatureLocatorOrigin.OUTSIDE_PLAN,
            note = "Only the built-in AI rule pauses while the selected classifier model is producing results",
            takeoverCapabilityId = COMMENT_CLASSIFIER_CAPABILITY
        ),
        CoreFeatureConflictSpec("comment.filter", "comment", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("comment_filter")),
        CoreFeatureConflictSpec("comment.topology", "comment", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("comment_topology", "low", "high")),
        CoreFeatureConflictSpec("comment.section", "comment", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("comment_section")),
        CoreFeatureConflictSpec("comment.reply_button", "comment", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("home.banner", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("banner")),
        CoreFeatureConflictSpec("home.top_bar", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("home_top")),
        CoreFeatureConflictSpec("home.recommend_purify", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("home_recommend_feed")),
        CoreFeatureConflictSpec("home.vertical_detail", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("home_recommend_feed")),
        CoreFeatureConflictSpec("home.tabs", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("home_tabs")),
        CoreFeatureConflictSpec("home.components", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("home_components")),
        CoreFeatureConflictSpec("home.story_feed", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("story_feed")),
        CoreFeatureConflictSpec("home.dynamic_tabs", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("dynamic_tabs")),
        CoreFeatureConflictSpec("home.full_numbers", "home_feed", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("full_numbers")),
        CoreFeatureConflictSpec("detail.video_relate", "detail_relate", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("video_relate")),
        CoreFeatureConflictSpec("detail.app_promotion", "detail_relate", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("follow.feed_style", "follow_page", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("mine.vip", "mine", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("mine_vip")),
        CoreFeatureConflictSpec("mine.components", "mine", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("mine", "mine_components", "mine_account_mine")),
        CoreFeatureConflictSpec("splash.ads", "splash", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.POINT_FAMILY, setOf("splash_ads")),
        CoreFeatureConflictSpec("splash.brand_custom", "splash", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN),
        CoreFeatureConflictSpec("hostui.bottom_bar", "home_chrome", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("bottom_bar")),
        CoreFeatureConflictSpec("hostui.top_bar", "home_chrome", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED, setOf("home_top")),
        CoreFeatureConflictSpec("hostui.card_style", "follow_page", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED),
        CoreFeatureConflictSpec("hostui.background_pages", "follow_page", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.MIXED),
        CoreFeatureConflictSpec("host_perf.idle_render", "host_perf", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.DIRECT_LOCATOR, note = "宿主离屏动画与跑马灯渲染节流需冷启动生效"),
        CoreFeatureConflictSpec("host_perf.chronos", "host_perf", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.DIRECT_LOCATOR, note = "Chronos 弹幕空闲节流与文本排版缓存需冷启动生效"),
        CoreFeatureConflictSpec("host_perf.lazy_process", "host_perf", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN, note = "宿主子进程预热、KDownloader 与小组件广播延迟优化需冷启动生效"),
        CoreFeatureConflictSpec("host_perf.runtime_trim", "host_perf", FeatureSuspensionMode.COLD_ONLY, FeatureLocatorOrigin.OUTSIDE_PLAN, note = "宿主 AVIF/Fresco/广告队列与日志裁剪优化需冷启动生效")
    )

    private val byId: Map<String, CoreFeatureConflictSpec> =
        Collections.unmodifiableMap(specs.associateBy(CoreFeatureConflictSpec::featureId))

    fun allSpecs(): List<CoreFeatureConflictSpec> = specs

    fun spec(featureId: String): CoreFeatureConflictSpec? = byId[featureId]

    fun byMode(mode: FeatureSuspensionMode): List<CoreFeatureConflictSpec> =
        specs.filter { it.mode == mode }

    fun isForbidden(featureId: String): Boolean =
        byId[featureId]?.mode != FeatureSuspensionMode.HOT_GATE &&
            byId[featureId]?.mode != FeatureSuspensionMode.COLD_ONLY

    fun isHotGatePilot(featureId: String): Boolean =
        byId[featureId]?.mode == FeatureSuspensionMode.HOT_GATE

    fun hotGatePilotIds(): Set<String> =
        byMode(FeatureSuspensionMode.HOT_GATE).mapTo(linkedSetOf()) { it.featureId }

    fun forbiddenIds(): Set<String> =
        byMode(FeatureSuspensionMode.FORBIDDEN).mapTo(linkedSetOf()) { it.featureId }
}
