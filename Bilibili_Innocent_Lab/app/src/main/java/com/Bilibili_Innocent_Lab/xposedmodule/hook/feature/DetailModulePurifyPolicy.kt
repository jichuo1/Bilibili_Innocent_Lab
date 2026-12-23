// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import java.lang.reflect.Method

/**
 * 旧版 `view.v1.ViewReply` 的顶层字段白名单。安装时验证生成的 `has*` 与 `clear*` 方法。
 * United 使用独立的切片契约，`CacheViewReply` 也有独立响应形状。
 * 字段清除回执只证明响应改写，页面是否消费该字段由真实宿主验证。
 */
internal object DetailModulePurifyPolicy {

    const val MOSS_CLASS = "com.bapis.bilibili.app.view.v1.ViewMoss"
    const val REPLY_CLASS = "com.bapis.bilibili.app.view.v1.ViewReply"
    const val REQUEST_CLASS = "com.bapis.bilibili.app.view.v1.ViewReq"

    /** 同步取详情：`executeView(ViewReq): ViewReply`（实测 9.11.0 / 8.84.0 一致）。 */
    const val SYNC_METHOD = "executeView"

    /** 异步取详情：`view(ViewReq, MossResponseHandler): void`。 */
    const val ASYNC_METHOD = "view"

    /** 每个目标各自一条协议面覆盖：同步 + 异步。 */
    const val PATHS_PER_TARGET = 2

    /**
     * @param fieldName protobuf 生成的驼峰字段名；`has*` / `clear*` 由它派生，
     *   不单独写死方法名，避免两处不一致。
     *
     *   刻意**不叫 `field`**：那是属性访问器里的软关键字，`"has$"` 拼接时会被解析成
     *   "引用 presence 自己的幕后字段"，而计算属性没有幕后字段，直接报
     *   `Property must be initialized`——报错位置还在访问器那一行，和真因差得很远。
     */
    data class Target(
        val capabilityId: String,
        val preferenceKey: String,
        val fieldName: String
    ) {
        val presence: String get() = "has$fieldName"
        val clear: String get() = "clear$fieldName"
    }

    /**
     * 字段清单集中在这一处：增删子项只改这里。
     *
     * 刻意**不含** `vipActive`：实测它只有 `get*` / `clear*`，**没有 `has*`**，
     * 无法在不猜测默认值的前提下判断"原来是否有内容"，而项目红线是
     * "`clear*` 对空字段静默成功，不能拿它当运行证据"。
     */
    val targets = listOf(
        Target("detail_honor_removed", FeaturePreferences.REMOVE_DETAIL_HONOR, "Honor"),
        Target(
            "detail_live_order_removed",
            FeaturePreferences.REMOVE_DETAIL_LIVE_ORDER,
            "LiveOrderInfo"
        ),
        Target("detail_ugc_season_removed", FeaturePreferences.REMOVE_DETAIL_UGC_SEASON, "UgcSeason"),
        Target("detail_up_vip_label_removed", FeaturePreferences.REMOVE_DETAIL_UP_VIP_LABEL, "Label")
    )

    /**
     * 话题标签不是"清一个字段"，而是"按特征筛一个 repeated 列表"，所以单独一类。
     *
     * 判别依据是**话题链接**，不是标签文字：存档响应（`Temp/view_unite.bin`，170068 字节）
     * 里话题标签的 uri 形如
     * `https://m.bilibili.com/topic-detail?topic_id=1255303&topic_name=AI+IN+ALL`，
     * 换任何话题都命中；而标签文字每个视频都不一样，按文字筛必漏。
     * 同一份响应里 `topic-detail` 只出现 1 次，说明标签列表里还可能有别的功能性标签，
     * 所以**只筛命中的项，不整清 `tag_`**。
     */
    object TopicTags {
        const val CAPABILITY_ID = "detail_topic_tags_removed"
        const val PREFERENCE_KEY = FeaturePreferences.REMOVE_DETAIL_TOPIC_TAGS
        const val TAG_CLASS = "com.bapis.bilibili.app.view.v1.Tag"

        /** 列表字段名；`getTagCount` / `getTagList` / `clearTag` / `addAllTag` 由它派生。 */
        const val FIELD_NAME = "Tag"
        const val URI_MARKER = "topic-detail"

        val presenceCount: String get() = "get${FIELD_NAME}Count"
        val list: String get() = "get${FIELD_NAME}List"
        val clear: String get() = "clear$FIELD_NAME"
        val addAll: String get() = "addAll$FIELD_NAME"

        fun isTopicTag(uri: String?): Boolean = uri != null && URI_MARKER in uri
    }

    /**
     * 面板与 Hook 共用的键清单（顺序即面板顺序）。
     *
     * 前四项是 `clear*` 型，最后一项是列表筛选型——UI 不关心这个区别，
     * 但 [DetailModuleReplyCleaner] 会按类型分别解析。
     */
    val preferenceKeys: List<String> = targets.map { it.preferenceKey } + TopicTags.PREFERENCE_KEY

    fun targetsFor(enabledKeys: Set<String>): List<Target> =
        targets.filter { it.preferenceKey in enabledKeys }

    fun topicTagsEnabled(enabledKeys: Set<String>): Boolean =
        TopicTags.PREFERENCE_KEY in enabledKeys

    /**
     * 最后一道运行期兜底：无论谁传进来什么方法，只有**无参的 `clear*`** 会被调用。
     *
     * 与 [PlayerInteractiveOverlayPolicy.applyClears] 同一条纪律——白名单在
     * [targets]，这里只保证不会因为解析出意外方法而调用带参重载或非 clear 方法。
     */
    fun callable(method: Method): Boolean =
        method.parameterCount == 0 && method.name.startsWith("clear")

    /** `has*` 必须返回 Boolean；返回别的类型说明解析到了不该用的重载。 */
    fun presenceOf(method: Method, target: Any): Boolean =
        method.invoke(target) as? Boolean
            ?: error("Unexpected presence result for ${method.name}")
}
