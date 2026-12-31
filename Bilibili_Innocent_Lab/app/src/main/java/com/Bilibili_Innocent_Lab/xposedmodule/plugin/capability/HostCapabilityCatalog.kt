// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.bilab.plugin.api.model.HostCapabilityDescriptor
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import java.util.Collections

internal data class HostCapabilitySpec(
    val descriptor: HostCapabilityDescriptor,
    val requiredFamilies: Set<PointFamily> = emptySet(),
    val optionalFamilies: Set<PointFamily> = emptySet(),
    val auxiliaryKeys: Set<String> = emptySet(),
    val pointIds: Set<String> = emptySet(),
    val writeEnabledInCurrentWave: Boolean = false,
    val requiresDirectLocator: Boolean = false
)

/**
 * 宿主对外开放能力的权威映射目录：
 * - 插件只能声明公共 `capabilityId`，不直接接触 app 内部 `PointFamily` 枚举；
 * - 依赖注入的 `AdaptPlanCatalog.closure` 仅扩大定位范围，绝不顺带授予被依赖家族的业务访问权（例如 `MINE_ENTRY`）。
 */
internal object HostCapabilityCatalog {
    const val CATALOG_VERSION = 3

    private val specs: List<HostCapabilitySpec> = listOf(
        // Wave 2 首批只读家族能力（无需额外后台 DEX）
        observeFamily(
            capabilityId = "host.comment.observe",
            displayName = "评论列表只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.COMMENT_LOW, PointFamily.COMMENT_HIGH, PointFamily.COMMENT_FILTER),
            pointIds = setOf("comment.low.bind", "comment.high.bind", "comment.filter.apply")
        ),
        observeFamily(
            capabilityId = "host.feed.recommend.observe",
            displayName = "首页推荐流只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.HOME_RECOMMEND_FEED),
            pointIds = setOf("feed.recommend.card")
        ),
        observeFamily(
            capabilityId = "host.detail.relate.observe",
            displayName = "播放详情相关推荐只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.VIDEO_RELATE),
            pointIds = setOf("detail.relate.item")
        ),
        observeFamily(
            capabilityId = "host.home.tabs.observe",
            displayName = "首页标签只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.HOME_TABS),
            pointIds = setOf("home.tabs.filter")
        ),
        observeFamily(
            capabilityId = "host.home.top_bar.observe",
            displayName = "首页顶栏只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.HOME_TOP_BAR),
            pointIds = setOf("home.top_bar.layout")
        ),
        observeFamily(
            capabilityId = "host.home.bottom_bar.observe",
            displayName = "首页底栏只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.BOTTOM_BAR),
            pointIds = setOf("home.bottom_bar.tab")
        ),
        observeFamily(
            capabilityId = "host.home.banner.observe",
            displayName = "首页横幅只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.BANNER),
            pointIds = setOf("home.banner.bind")
        ),
        observeFamily(
            capabilityId = "host.home.components.observe",
            displayName = "首页组件只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.HOME_COMPONENTS),
            pointIds = setOf("home.components.render")
        ),
        observeFamily(
            capabilityId = "host.home.dynamic_tabs.observe",
            displayName = "动态标签页只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.DYNAMIC_TABS),
            pointIds = setOf("home.dynamic_tabs.list")
        ),
        observeFamily(
            capabilityId = "host.home.story_feed.observe",
            displayName = "Story 信息流只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.STORY_FEED),
            pointIds = setOf("home.story_feed.item")
        ),
        observeFamily(
            capabilityId = "host.mine.components.observe",
            displayName = "我的页面组件只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.MINE_COMPONENTS),
            pointIds = setOf("mine.components.item")
        ),
        observeFamily(
            capabilityId = "host.mine.account.observe",
            displayName = "我的页面账户资料只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.MINE_ACCOUNT_MINE),
            pointIds = setOf("mine.account.info")
        ),
        observeFamily(
            capabilityId = "host.mine.vip.observe",
            displayName = "我的页面会员卡片只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.MINE_VIP),
            pointIds = setOf("mine.vip.badge")
        ),
        observeFamily(
            capabilityId = "host.player.status_bar.observe",
            displayName = "播放器状态栏只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.PLAYER_STATUS_BAR),
            pointIds = setOf("player.status_bar.render")
        ),
        observeFamily(
            capabilityId = "host.player.portrait.observe",
            displayName = "竖屏播放器只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.PLAYER_PORTRAIT),
            pointIds = setOf("player.portrait.layout")
        ),
        observeFamily(
            capabilityId = "host.player.overlays.observe",
            displayName = "播放器交互浮层只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.PLAYER_INTERACTIVE_OVERLAYS),
            pointIds = setOf("player.overlays.bind")
        ),
        observeFamily(
            capabilityId = "host.splash.ads.observe",
            displayName = "开屏加载只读观察",
            requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK,
            families = setOf(PointFamily.SPLASH_ADS),
            pointIds = setOf("splash.ads.load")
        ),

        // 带辅助 DEX / 专用管道 / 原生载荷的能力边界（Wave 4–7 逐步放开写与物化）
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.update.block",
                version = 1,
                displayName = "宿主更新请求检查",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK
            ),
            requiredFamilies = setOf(PointFamily.BLOCK_UPDATE),
            auxiliaryKeys = setOf("dex.assist"),
            pointIds = setOf("update.check.invoke")
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.player.quality",
                version = 1,
                displayName = "默认清晰度适配点",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK
            ),
            requiredFamilies = setOf(PointFamily.PLAYER_QUALITY),
            auxiliaryKeys = setOf("dex.assist.player_quality"),
            pointIds = setOf("player.quality.select")
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.player.pause_ad",
                version = 1,
                displayName = "暂停广告接口",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK
            ),
            requiredFamilies = setOf(PointFamily.PAUSE),
            auxiliaryKeys = setOf("paused_ad_dex"),
            pointIds = setOf("player.pause_ad.show")
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.comment.purify",
                version = 1,
                displayName = "评论净化扩展接口",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK
            ),
            requiredFamilies = setOf(PointFamily.COMMENT_PURIFY),
            auxiliaryKeys = setOf("comment_purify_dex"),
            pointIds = setOf("comment.purify.item")
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.player.sponsorblock_client",
                version = 1,
                displayName = "商单跳过独立网络查询",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L1_CONTENT_FILTER,
                requiresNativePayload = false
            )
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.comment.visibility_evidence",
                version = 1,
                displayName = "评论可见性匿名核验与证据归并",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L1_CONTENT_FILTER,
                requiresNativePayload = false
            )
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = CoreFeatureConflictCatalog.COMMENT_CLASSIFIER_CAPABILITY,
                version = 1,
                displayName = "评论分类器原生推理",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L3_NATIVE_OR_PRIVILEGED,
                requiresNativePayload = true
            )
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.comment.topology",
                version = 1,
                displayName = "评论回复脉络与 Compose/KMP 点",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK
            ),
            requiredFamilies = setOf(PointFamily.COMMENT_TOPOLOGY),
            auxiliaryKeys = setOf("dex.assist.comment_topology", "compose_kmp_wire"),
            pointIds = setOf("comment.topology.tree")
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.danmaku.batch",
                version = 1,
                displayName = "弹幕零装箱批过滤与染色",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L1_CONTENT_FILTER
            ),
            pointIds = setOf("danmaku.batch.filter"),
            writeEnabledInCurrentWave = true
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.wire.grpc",
                version = 1,
                displayName = "gRPC/KMP Wire 包过滤与改写",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
                supportedProcesses = setOf(PluginProcessScope.MAIN),
                requiredPermission = PluginPermission.L2_ADAPT_AND_HOOK
            ),
            auxiliaryKeys = setOf("kmp_grpc_wire"),
            pointIds = setOf("wire.grpc.packet"),
            writeEnabledInCurrentWave = true
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.media.audio_ort",
                version = 1,
                displayName = "语音增强 ORT 原生流水线",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
                supportedProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
                requiredPermission = PluginPermission.L3_NATIVE_OR_PRIVILEGED,
                requiresNativePayload = true
            ),
            pointIds = setOf("direct.audio_track.write"),
            requiresDirectLocator = true
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.media.frame_qcom",
                version = 1,
                displayName = "高通运动估计与窗口几何原生能力",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
                supportedProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
                requiredPermission = PluginPermission.L3_NATIVE_OR_PRIVILEGED,
                requiresNativePayload = true
            ),
            pointIds = setOf("direct.media_codec.render", "direct.surface_view.frame"),
            requiresDirectLocator = true
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.media.frame_interpolation",
                version = 1,
                displayName = "播放插帧与帧输出流水线",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE, PluginCapabilityAccessMode.WRITE),
                supportedProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
                requiredPermission = PluginPermission.L3_NATIVE_OR_PRIVILEGED,
                requiresNativePayload = true
            ),
            pointIds = setOf("direct.media_codec.render", "direct.surface_view.frame"),
            requiresDirectLocator = true
        ),
        HostCapabilitySpec(
            descriptor = HostCapabilityDescriptor(
                capabilityId = "host.media.visual_sr_cls",
                version = 1,
                displayName = "超分自动场景识别原生推理",
                supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
                supportedProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
                requiredPermission = PluginPermission.L3_NATIVE_OR_PRIVILEGED,
                requiresNativePayload = true
            ),
            pointIds = setOf("direct.surface_view.frame"),
            requiresDirectLocator = true
        )
    )

    private val byId: Map<String, HostCapabilitySpec> =
        Collections.unmodifiableMap(specs.associateBy { it.descriptor.capabilityId })

    fun spec(capabilityId: String): HostCapabilitySpec? = byId[capabilityId]

    fun allSpecs(): List<HostCapabilitySpec> = Collections.unmodifiableList(specs)

    fun allDescriptors(): List<HostCapabilityDescriptor> = specs.map { it.descriptor }

    /**
     * 单一真源强制能力校验：仅拦截 `optional == false` 且当前模块不认识或版本区间不匹配的宿主能力；
     * `optional == true` 的未来能力继续放行，访问模式与权限闭包仍由 [PluginAdaptDemand] 在运行时预检。
     */
    fun unsupportedMandatoryRequirements(
        requires: List<PluginCapabilityRequirement>
    ): List<PluginCapabilityRequirement> = requires.filter { req ->
        if (req.optional) return@filter false
        val spec = spec(req.capabilityId) ?: return@filter true
        spec.descriptor.version !in req.versionRange
    }

    private fun observeFamily(
        capabilityId: String,
        displayName: String,
        requiredPermission: PluginPermission,
        families: Set<PointFamily>,
        pointIds: Set<String>
    ): HostCapabilitySpec = HostCapabilitySpec(
        descriptor = HostCapabilityDescriptor(
            capabilityId = capabilityId,
            version = 1,
            displayName = displayName,
            supportedAccessModes = setOf(PluginCapabilityAccessMode.OBSERVE),
            supportedProcesses = setOf(PluginProcessScope.MAIN),
            requiredPermission = requiredPermission
        ),
        requiredFamilies = families,
        pointIds = pointIds
    )
}
