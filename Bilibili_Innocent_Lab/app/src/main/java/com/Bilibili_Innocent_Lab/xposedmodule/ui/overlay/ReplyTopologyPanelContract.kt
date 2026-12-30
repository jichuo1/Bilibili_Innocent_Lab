// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import android.content.Context
import android.content.res.Configuration
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyGraph
import kotlin.math.roundToInt

/**
 * 悬浮面板的一次附着代次。所有异步 UI 更新都必须携带该代次，旧回复区的迟到结果
 * 因而不能覆盖后来打开的面板。
 */
internal data class ReplyTopologyPanelSession(val id: Long)

internal enum class ReplyTopologyPanelPhase {
    IDLE,
    LOADING,
    COMPLETE,
    PARTIAL,
    ERROR,
    RESOURCE_LIMIT,
    LOCATING
}

/**
 * 面板状态只保存数值和短提示，不持有 ReplyInfo、CommentItem 或任何宿主 View。
 */
internal data class ReplyTopologyPanelState(
    val phase: ReplyTopologyPanelPhase,
    val loadedCount: Int = 0,
    val expectedCount: Int? = null,
    val message: String? = null,
    val canRetry: Boolean = false,
    val canContinue: Boolean = false,
    val canProbeVisibility: Boolean = false,
    val probingVisibility: Boolean = false,
    val visibilityMessage: String? = null,
    val canAppealVisibility: Boolean = false,
    val selfMid: Long = 0L,
    val selfSentRpids: Set<Long> = emptySet(),
    val probingRpid: Long? = null
) {
    init {
        require(loadedCount >= 0) { "loadedCount must not be negative" }
        require(expectedCount == null || expectedCount >= 0) {
            "expectedCount must not be negative"
        }
    }

    companion object {
        fun loading(loadedCount: Int, expectedCount: Int? = null, message: String? = null) =
            ReplyTopologyPanelState(
                phase = ReplyTopologyPanelPhase.LOADING,
                loadedCount = loadedCount,
                expectedCount = expectedCount,
                message = message
            )

        fun complete(loadedCount: Int, message: String? = null) =
            ReplyTopologyPanelState(
                phase = ReplyTopologyPanelPhase.COMPLETE,
                loadedCount = loadedCount,
                expectedCount = loadedCount,
                message = message
            )

        fun partial(
            loadedCount: Int,
            expectedCount: Int? = null,
            message: String? = null,
            canRetry: Boolean = true
        ) = ReplyTopologyPanelState(
            phase = ReplyTopologyPanelPhase.PARTIAL,
            loadedCount = loadedCount,
            expectedCount = expectedCount,
            message = message,
            canRetry = canRetry
        )

        fun error(message: String, loadedCount: Int = 0, canRetry: Boolean = true) =
            ReplyTopologyPanelState(
                phase = ReplyTopologyPanelPhase.ERROR,
                loadedCount = loadedCount,
                message = message,
                canRetry = canRetry
            )

        fun resourceLimit(
            loadedCount: Int,
            expectedCount: Int? = null,
            message: String? = null
        ) = ReplyTopologyPanelState(
            phase = ReplyTopologyPanelPhase.RESOURCE_LIMIT,
            loadedCount = loadedCount,
            expectedCount = expectedCount,
            message = message,
            canContinue = true
        )

        fun locating(loadedCount: Int, message: String? = null) =
            ReplyTopologyPanelState(
                phase = ReplyTopologyPanelPhase.LOCATING,
                loadedCount = loadedCount,
                message = message
            )
    }
}

/**
 * [stablePrefixLength] 是后台构图器给出的性能提示：若它覆盖旧图全部节点，UI 可仅插入
 * 新增尾部而不刷新已有行。调用方只有在 rpid 和显示字段均未变化时才可填写非零值。
 */
internal data class ReplyTopologyRenderSnapshot(
    val graph: ReplyTopologyGraph,
    val selectedRpid: Long? = null,
    val stablePrefixLength: Int = 0
) {
    init {
        require(stablePrefixLength in 0..graph.size) {
            "stablePrefixLength must be within graph bounds"
        }
    }
}

internal data class ReplyTopologyPanelPosition(
    val horizontalFraction: Float,
    val verticalFraction: Float
) {
    fun normalized() = ReplyTopologyPanelPosition(
        horizontalFraction.coerceIn(0f, 1f),
        verticalFraction.coerceIn(0f, 1f)
    )
}

/**
 * 宿主语言对应的一次性文案快照。面板和 RecyclerView 绑定期间只读该对象，避免在热路径
 * 重复访问 Configuration，也不依赖模块资源注入是否已完成。
 */
internal data class ReplyTopologyPanelStrings(
    val title: String,
    val retry: String,
    val continueLoading: String,
    val completeTree: String,
    val viewPath: String,
    val depthFormat: String,
    val compressedDepthFormat: String,
    val compressedHint: String,
    val treeLoadedFormat: String,
    val earlierAncestorsFormat: String,
    val pathScopeHint: String,
    val treeGestureHint: String,
    val treeFit: String,
    val treeCenter: String,
    val treeLocate: String,
    val treeText: String,
    val treeSelectHint: String,
    val treeFilteredTarget: String,
    val treeOverviewHint: String,
    val closeTree: String,
    val filterHint: String,
    val export: String,
    val exportEmpty: String,
    val exportSuccess: String,
    val exportFailed: String,
    val exportTooLarge: String,
    val panelDescription: String,
    val dragDescription: String,
    val closeDescription: String,
    val collapsePanel: String,
    val collapseDescription: String,
    val expandPanel: String,
    val expandDescription: String,
    val opacityLabel: String,
    val opacityDescription: String,
    val listDescription: String,
    val idleMessage: String,
    val loadingMessage: String,
    val completeMessage: String,
    val partialMessage: String,
    val errorMessage: String,
    val resourceLimitMessage: String,
    val memoryLimitMessage: String,
    val pageTruncatedMessage: String,
    val resourcePausedMessage: String,
    val locatingMessage: String,
    val locateUnsupportedMessage: String,
    val networkPartialMessage: String,
    val loadErrorMessage: String,
    val filteredAuthor: String,
    val unavailableAuthor: String,
    val unknownAuthor: String,
    val filteredMessage: String,
    val unavailableMessage: String,
    val emptyMessage: String,
    val cycleMessage: String,
    val selfParentMessage: String,
    val missingParentMessage: String,
    val duplicateConflictMessage: String,
    val rootPrefix: String,
    val repeatedOffsetMessage: String,
    val noProgressMessage: String,
    val invalidPageMessage: String,
    val partialRepliesMessage: String,
    val descriptionSeparator: String,
    private val branchUnit: String?,
    val probeVisibility: String,
    val probingVisibilityChip: String,
    val probingVisibility: String,
    val probePluginUnavailable: String,
    val probeResultPublic: String,
    val probeResultNotSeenWithCurrent: String,
    val probeResultNotSeen: String,
    val probeResultRemoved: String,
    val probeResultSelfOnly: String,
    val probeResultSendRejected: String,
    val probeResultCurrentOnly: String,
    val probeResultConflict: String,
    val probeResultStale: String,
    val probeResultRateLimited: String,
    val probeResultAccessUnavailable: String,
    val probeResultNetworkFailed: String,
    val probeResultIncompleteFormat: String,
    val probeResultInsufficient: String,
    val probeResultRevoked: String,
    val probeResultLocalFilteredSuffix: String,
    val probeResultCacheSuffix: String,
    val probeAutoPrefix: String,
    val probeAutoRecheckDegraded: String,
    val probeAutoRecheckRecovered: String,
    val probeThreadSelectionSuffix: String,
    val probeThreadClosedSuffix: String,
    val probeRecheckDegradedSuffix: String,
    val probeAppealAction: String,
    val probeAppealOpenFailed: String
) {
    fun depthLabel(depth: Int): String = depthFormat.format(depth.toLong().coerceAtLeast(0L) + 1L)
    fun branchCount(count: Int): String = if (branchUnit != null) {
        "$count $branchUnit"
    } else {
        "$count ${if (count == 1) "branch" else "branches"}"
    }

    companion object {
        /**
         * 默认使用宿主进程已缓存的模块语言；显式标签仅用于低频面板快照/测试，不会触发
         * Provider 查询。system 根据设备系统 Locale 解析，不受宿主应用语言覆盖影响。
         */
        fun resolve(
            context: Context,
            explicitSelectionTag: String? = null
        ): ReplyTopologyPanelStrings = when (
            InjectedUiLocale.resolveEffectiveTag(context, explicitSelectionTag)
        ) {
            InjectedUiLocale.TAG_SIMPLIFIED_CHINESE -> SIMPLIFIED_CHINESE
            InjectedUiLocale.TAG_TRADITIONAL_CHINESE -> TRADITIONAL_CHINESE
            else -> ENGLISH
        }

        private val SIMPLIFIED_CHINESE = ReplyTopologyPanelStrings(
            title = "回复脉络",
            retry = "重试",
            continueLoading = "继续",
            completeTree = "完整树状图",
            viewPath = "查看路径",
            depthFormat = "第 %d 层",
            compressedDepthFormat = "已压缩 %d 层",
            compressedHint = "部分层级已压缩",
            treeLoadedFormat = "当前已载入 %d 条回复",
            earlierAncestorsFormat = "更早还有 %d 级上级",
            pathScopeHint = "高亮选中回复的全部上级与后代，其他分支淡化；点选节点切换高亮",
            treeGestureHint = "单指拖动 · 双指缩放",
            treeFit = "适配视野",
            treeCenter = "回到选中",
            treeLocate = "定位回复",
            treeText = "查看文本",
            treeSelectHint = "点选节点后可查看路径或文本",
            treeFilteredTarget = "该回复不在当前筛选中，可清空筛选后查看",
            treeOverviewHint = "放大后显示节点文字",
            closeTree = "关闭树状图",
            filterHint = "按作者或回复关键词筛选",
            export = "导出",
            exportEmpty = "暂无可导出的回复",
            exportSuccess = "已复制 %d 条回复",
            exportFailed = "复制失败，请重试",
            exportTooLarge = "内容较多，请先筛选后再导出",
            panelDescription = "回复脉络悬浮面板",
            dragDescription = "拖动回复脉络面板",
            closeDescription = "关闭回复脉络",
            collapsePanel = "收起",
            collapseDescription = "收起回复脉络面板",
            expandPanel = "展开",
            expandDescription = "展开回复脉络面板",
            opacityLabel = "背景透明度",
            opacityDescription = "调节回复脉络面板背景透明度",
            listDescription = "回复脉络列表",
            idleMessage = "准备分析回复关系",
            loadingMessage = "正在整理回复脉络…",
            completeMessage = "全部可用回复已加载",
            partialMessage = "当前显示部分脉络",
            errorMessage = "加载失败，已保留现有内容",
            resourceLimitMessage = "已暂停自动加载，以避免影响页面性能",
            memoryLimitMessage = "回复过多，已暂停加载以保护宿主内存",
            pageTruncatedMessage = "本页回复未能完整读取，已保留部分结果",
            resourcePausedMessage = "已暂停自动加载，可按需继续",
            locatingMessage = "正在定位对应回复…",
            locateUnsupportedMessage = "当前哔哩哔哩版本暂不支持精确定位",
            networkPartialMessage = "网络请求失败，已保留当前脉络",
            loadErrorMessage = "回复脉络加载失败",
            filteredAuthor = "已按当前规则隐藏",
            unavailableAuthor = "不可见回复",
            unknownAuthor = "未知用户",
            filteredMessage = "该回复已按当前过滤规则隐藏",
            unavailableMessage = "该回复可能已删除、不可见或尚未加载",
            emptyMessage = "无可显示文本",
            cycleMessage = "关系环已安全断开",
            selfParentMessage = "自引用已安全断开",
            missingParentMessage = "上级回复不可见",
            duplicateConflictMessage = "重复数据存在差异",
            rootPrefix = "主评论",
            repeatedOffsetMessage = "分页游标重复，已安全停止",
            noProgressMessage = "连续分页没有新增回复，已安全停止",
            invalidPageMessage = "分页数据无效，已保留当前脉络",
            partialRepliesMessage = "当前显示部分回复脉络",
            descriptionSeparator = "，",
            branchUnit = "个分支",
            probeVisibility = "核验可见性",
            probingVisibilityChip = "核验中…",
            probingVisibility = "正在匿名核验评论可见性…",
            probePluginUnavailable = "请先安装并启用「评论可见性核验」官方插件",
            probeResultPublic = "公开可见（匿名视角可查得）",
            probeResultNotSeenWithCurrent = "当前视角可见，完整匿名扫描未见（可能为仅自己可见或审核中）",
            probeResultNotSeen = "完整匿名扫描未见（未直接确认删除）",
            probeResultRemoved = "平台返回已删除或不存在",
            probeResultSelfOnly = "平台标注仅自己可见",
            probeResultSendRejected = "发送回执已被平台拒绝",
            probeResultCurrentOnly = "仅确认当前视角可见（匿名核验未完成）",
            probeResultConflict = "观察证据存在冲突，建议稍后重试",
            probeResultStale = "核验结果已过期，请重新核验",
            probeResultRateLimited = "触发风控或限流，本次未完成匿名核验",
            probeResultAccessUnavailable = "评论区关闭、需登录或内容不可用，无法匿名核验",
            probeResultNetworkFailed = "网络或超时异常，本次未完成匿名核验",
            probeResultIncompleteFormat = "已匿名扫描 %d/%s 页但未扫完，暂无法确认",
            probeResultInsufficient = "证据不足，暂无法确认公开可见状态",
            probeResultRevoked = "会话已失效，请重新打开回复脉络",
            probeResultLocalFilteredSuffix = "（同时被本地规则过滤）",
            probeResultCacheSuffix = " · 缓存",
            probeAutoPrefix = "发评核验：",
            probeAutoRecheckDegraded = "评论复查告警：此前公开可见的评论现已匿名不可见（疑似后续被审核或仅自己可见）",
            probeAutoRecheckRecovered = "评论复查通过：该评论现已公开可见",
            probeThreadSelectionSuffix = " · 精选评论区",
            probeThreadClosedSuffix = " · 评论区已关闭",
            probeRecheckDegradedSuffix = " · 状态较上次降级",
            probeAppealAction = "去申诉",
            probeAppealOpenFailed = "未能打开官方申诉页，请在 B 站客户端内提交申诉"
        )

        private val TRADITIONAL_CHINESE = ReplyTopologyPanelStrings(
            title = "回覆脈絡",
            retry = "重試",
            continueLoading = "繼續",
            completeTree = "完整樹狀圖",
            viewPath = "查看路徑",
            depthFormat = "第 %d 層",
            compressedDepthFormat = "已壓縮 %d 層",
            compressedHint = "部分層級已壓縮",
            treeLoadedFormat = "目前已載入 %d 條回覆",
            earlierAncestorsFormat = "更早還有 %d 級上層",
            pathScopeHint = "高亮所選回覆的全部上層與後代，其他分支淡化；選取節點切換高亮",
            treeGestureHint = "單指拖曳 · 雙指縮放",
            treeFit = "適配視野",
            treeCenter = "回到選取",
            treeLocate = "定位回覆",
            treeText = "查看文字",
            treeSelectHint = "選取節點後可查看路徑或文字",
            treeFilteredTarget = "此回覆不在目前篩選中，可清空篩選後查看",
            treeOverviewHint = "放大後顯示節點文字",
            closeTree = "關閉樹狀圖",
            filterHint = "依作者或回覆關鍵詞篩選",
            export = "匯出",
            exportEmpty = "暫無可匯出的回覆",
            exportSuccess = "已複製 %d 條回覆",
            exportFailed = "複製失敗，請重試",
            exportTooLarge = "內容較多，請先篩選後再匯出",
            panelDescription = "回覆脈絡浮動面板",
            dragDescription = "拖曳回覆脈絡面板",
            closeDescription = "關閉回覆脈絡",
            collapsePanel = "收合",
            collapseDescription = "收合回覆脈絡面板",
            expandPanel = "展開",
            expandDescription = "展開回覆脈絡面板",
            opacityLabel = "背景透明度",
            opacityDescription = "調整回覆脈絡面板背景透明度",
            listDescription = "回覆脈絡清單",
            idleMessage = "準備分析回覆關係",
            loadingMessage = "正在整理回覆脈絡…",
            completeMessage = "全部可用回覆已載入",
            partialMessage = "目前顯示部分脈絡",
            errorMessage = "載入失敗，已保留現有內容",
            resourceLimitMessage = "已暫停自動載入，以避免影響頁面效能",
            memoryLimitMessage = "回覆過多，已暫停載入以保護宿主記憶體",
            pageTruncatedMessage = "本頁回覆未能完整讀取，已保留部分結果",
            resourcePausedMessage = "已暫停自動載入，可視需要繼續",
            locatingMessage = "正在定位對應回覆…",
            locateUnsupportedMessage = "目前嗶哩嗶哩版本暫不支援精確定位",
            networkPartialMessage = "網路請求失敗，已保留目前脈絡",
            loadErrorMessage = "回覆脈絡載入失敗",
            filteredAuthor = "已依目前規則隱藏",
            unavailableAuthor = "不可見回覆",
            unknownAuthor = "未知使用者",
            filteredMessage = "此回覆已依目前篩選規則隱藏",
            unavailableMessage = "此回覆可能已刪除、不可見或尚未載入",
            emptyMessage = "沒有可顯示的文字",
            cycleMessage = "關係環已安全斷開",
            selfParentMessage = "自我引用已安全斷開",
            missingParentMessage = "上層回覆不可見",
            duplicateConflictMessage = "重複資料存在差異",
            rootPrefix = "主評論",
            repeatedOffsetMessage = "分頁游標重複，已安全停止",
            noProgressMessage = "連續分頁沒有新增回覆，已安全停止",
            invalidPageMessage = "分頁資料無效，已保留目前脈絡",
            partialRepliesMessage = "目前顯示部分回覆脈絡",
            descriptionSeparator = "，",
            branchUnit = "個分支",
            probeVisibility = "核驗可見性",
            probingVisibilityChip = "核驗中…",
            probingVisibility = "正在匿名核驗評論可見性…",
            probePluginUnavailable = "請先安裝並啟用「評論可見性核驗」官方外掛",
            probeResultPublic = "公開可見（匿名視角可查得）",
            probeResultNotSeenWithCurrent = "目前視角可見，完整匿名掃描未見（可能為僅自己可見或審核中）",
            probeResultNotSeen = "完整匿名掃描未見（未直接確認刪除）",
            probeResultRemoved = "平台回傳已刪除或不存在",
            probeResultSelfOnly = "平台標註僅自己可見",
            probeResultSendRejected = "傳送回執已被平台拒絕",
            probeResultCurrentOnly = "僅確認目前視角可見（匿名核驗未完成）",
            probeResultConflict = "觀察證據存在衝突，建議稍後重試",
            probeResultStale = "核驗結果已過期，請重新核驗",
            probeResultRateLimited = "觸發風控或限流，本次未完成匿名核驗",
            probeResultAccessUnavailable = "評論區關閉、需登入或內容不可用，無法匿名核驗",
            probeResultNetworkFailed = "網路或逾時異常，本次未完成匿名核驗",
            probeResultIncompleteFormat = "已匿名掃描 %d/%s 頁但未掃完，暫無法確認",
            probeResultInsufficient = "證據不足，暫無法確認公開可見狀態",
            probeResultRevoked = "工作階段已失效，請重新開啟回覆脈絡",
            probeResultLocalFilteredSuffix = "（同時被本機規則過濾）",
            probeResultCacheSuffix = " · 快取",
            probeAutoPrefix = "發評核驗：",
            probeAutoRecheckDegraded = "評論複查告警：此前公開可見的評論現已匿名不可見（疑似後續被審核或僅自己可見）",
            probeAutoRecheckRecovered = "評論複查通過：該評論現已公開可見",
            probeThreadSelectionSuffix = " · 精選評論區",
            probeThreadClosedSuffix = " · 評論區已關閉",
            probeRecheckDegradedSuffix = " · 狀態較上次降級",
            probeAppealAction = "去申訴",
            probeAppealOpenFailed = "未能開啟官方申訴頁，請在 B 站用戶端內提交申訴"
        )

        private val ENGLISH = ReplyTopologyPanelStrings(
            title = "Reply context",
            retry = "Retry",
            continueLoading = "Continue",
            completeTree = "Full tree",
            viewPath = "View path",
            depthFormat = "Level %d",
            compressedDepthFormat = "%d levels compressed",
            compressedHint = "Some levels are compressed",
            treeLoadedFormat = "%d replies currently loaded",
            earlierAncestorsFormat = "%d earlier ancestors",
            pathScopeHint = "Highlight all ancestors and descendants; dim other branches. Select a node to change focus",
            treeGestureHint = "Drag to pan · Pinch to zoom",
            treeFit = "Fit view",
            treeCenter = "Center selected",
            treeLocate = "Locate reply",
            treeText = "View text",
            treeSelectHint = "Select a node to view its path or text",
            treeFilteredTarget = "This reply is outside the current filter. Clear the filter to locate it",
            treeOverviewHint = "Zoom in to read node text",
            closeTree = "Close tree",
            filterHint = "Filter by author or reply",
            export = "Export",
            exportEmpty = "No replies to export",
            exportSuccess = "Copied %d replies",
            exportFailed = "Could not copy. Please try again",
            exportTooLarge = "Filter the replies to export less text",
            panelDescription = "Reply context floating panel",
            dragDescription = "Drag reply context panel",
            closeDescription = "Close reply context",
            collapsePanel = "Collapse",
            collapseDescription = "Collapse the reply context panel",
            expandPanel = "Expand",
            expandDescription = "Expand the reply context panel",
            opacityLabel = "Background opacity",
            opacityDescription = "Adjust reply context panel background opacity",
            listDescription = "Reply context list",
            idleMessage = "Ready to analyze reply relationships",
            loadingMessage = "Building reply context…",
            completeMessage = "All available replies loaded",
            partialMessage = "Showing partial reply context",
            errorMessage = "Loading failed; existing content was kept",
            resourceLimitMessage = "Automatic loading paused to protect page performance",
            memoryLimitMessage = "Too many replies; loading paused to protect host memory",
            pageTruncatedMessage = "This page could not be read completely; partial results were kept",
            resourcePausedMessage = "Automatic loading paused; continue when needed",
            locatingMessage = "Locating the selected reply…",
            locateUnsupportedMessage = "Precise locating is unavailable in this Bilibili version",
            networkPartialMessage = "Network request failed; current context was kept",
            loadErrorMessage = "Failed to load reply context",
            filteredAuthor = "Hidden by current rules",
            unavailableAuthor = "Unavailable reply",
            unknownAuthor = "Unknown user",
            filteredMessage = "This reply is hidden by the current filter rules",
            unavailableMessage = "This reply may be deleted, unavailable, or not loaded yet",
            emptyMessage = "No displayable text",
            cycleMessage = "Relationship cycle safely detached",
            selfParentMessage = "Self reference safely detached",
            missingParentMessage = "Parent reply unavailable",
            duplicateConflictMessage = "Duplicate data differs",
            rootPrefix = "Root comment",
            repeatedOffsetMessage = "Repeated page cursor; loading stopped safely",
            noProgressMessage = "No new replies on consecutive pages; loading stopped safely",
            invalidPageMessage = "Invalid page data; current context was kept",
            partialRepliesMessage = "Showing partial reply context",
            descriptionSeparator = ", ",
            branchUnit = null,
            probeVisibility = "Check visibility",
            probingVisibilityChip = "Checking…",
            probingVisibility = "Checking comment visibility anonymously…",
            probePluginUnavailable = "Install and enable the Comment Visibility plugin first",
            probeResultPublic = "Publicly visible (found anonymously)",
            probeResultNotSeenWithCurrent = "Visible to you, not found in full anonymous scan (may be self-only or under review)",
            probeResultNotSeen = "Not found in full anonymous scan (deletion not explicitly confirmed)",
            probeResultRemoved = "Platform reported removed or missing",
            probeResultSelfOnly = "Platform marked self-only",
            probeResultSendRejected = "Send receipt rejected by platform",
            probeResultCurrentOnly = "Visible in current view only (anonymous check incomplete)",
            probeResultConflict = "Conflicting evidence observed; try again later",
            probeResultStale = "Evidence expired; check again",
            probeResultRateLimited = "Rate limited or risk-checked; anonymous scan incomplete",
            probeResultAccessUnavailable = "Thread closed, login required, or unavailable anonymously",
            probeResultNetworkFailed = "Network error or timeout; anonymous scan incomplete",
            probeResultIncompleteFormat = "Scanned %d/%s pages anonymously without finishing",
            probeResultInsufficient = "Insufficient evidence to confirm public visibility",
            probeResultRevoked = "Session expired; reopen reply context",
            probeResultLocalFilteredSuffix = " (also filtered locally)",
            probeResultCacheSuffix = " · cached",
            probeAutoPrefix = "Post check: ",
            probeAutoRecheckDegraded = "Recheck alert: previously public comment is no longer found anonymously",
            probeAutoRecheckRecovered = "Recheck passed: comment is now publicly visible",
            probeThreadSelectionSuffix = " · Curated thread",
            probeThreadClosedSuffix = " · Thread closed",
            probeRecheckDegradedSuffix = " · Degraded since last check",
            probeAppealAction = "Appeal",
            probeAppealOpenFailed = "Could not open the official appeal page"
        )
    }
}

internal data class ReplyTopologyPanelConfig(
    val strings: ReplyTopologyPanelStrings,
    val title: String = strings.title,
    val widthFraction: Float = 0.86f,
    val heightFraction: Float = 0.62f,
    val minWidthDp: Int = 280,
    val maxWidthDp: Int = 440,
    val minHeightDp: Int = 300,
    val maxHeightDp: Int = 580,
    val minBackgroundOpacity: Float = 0.35f,
    val initialBackgroundOpacity: Float = 0.90f,
    val initialPosition: ReplyTopologyPanelPosition = ReplyTopologyPanelPosition(0.94f, 0.18f),
    val theme: ReplyTopologyPanelTheme? = null
) {
    init {
        require(widthFraction > 0f) { "widthFraction must be positive" }
        require(heightFraction > 0f) { "heightFraction must be positive" }
        require(minWidthDp > 0 && maxWidthDp >= minWidthDp)
        require(minHeightDp > 0 && maxHeightDp >= minHeightDp)
        require(minBackgroundOpacity in 0.15f..1f)
        require(initialBackgroundOpacity in minBackgroundOpacity..1f)
    }
}

internal data class ReplyTopologyPanelTheme(
    val backgroundColor: Int,
    val strokeColor: Int,
    val primaryTextColor: Int,
    val secondaryTextColor: Int,
    val accentColor: Int,
    val trackColor: Int,
    val selectedColor: Int,
    val rippleColor: Int,
    val errorColor: Int
) {
    /** 回复作者名用色：先向次级文本弱化一档（弱于正文、强于元信息），再向主题强调色
     *  （B 粉）混合出可辨识的粉调，与正文正文色明显区分；root 作者名保留纯强调色作为
     *  更强锚点。不使用 alpha 半透明，避免随面板背景透明度滑条变化而漂移。 */
    val authorTextColor: Int
        get() {
            val softened = blendColor(
                primaryTextColor,
                secondaryTextColor,
                AUTHOR_TEXT_TOWARD_SECONDARY_FRACTION
            )
            return blendColor(softened, accentColor, AUTHOR_TEXT_TOWARD_ACCENT_FRACTION)
        }

    companion object {
        /** 作者名向次级色靠拢的比例；0=正文同色，1=与元信息同色。 */
        internal const val AUTHOR_TEXT_TOWARD_SECONDARY_FRACTION = 0.4f

        /** 弱化后再向主题强调色（B 粉）混合的比例；负责与正文拉开可辨识的色相差。 */
        internal const val AUTHOR_TEXT_TOWARD_ACCENT_FRACTION = 0.35f

        /** ARGB 各通道线性插值的实色混合；输出 alpha 取主色的 alpha。纯函数，供 JVM 测试。 */
        internal fun blendColor(primary: Int, secondary: Int, fraction: Float): Int {
            val f = fraction.coerceIn(0f, 1f)
            fun channel(shift: Int): Int {
                val p = primary shr shift and 0xFF
                val s = secondary shr shift and 0xFF
                return (p + ((s - p) * f).roundToInt()).coerceIn(0, 0xFF)
            }
            val a = primary shr 24 and 0xFF
            val r = channel(16)
            val g = channel(8)
            val b = channel(0)
            return a shl 24 or (r shl 16) or (g shl 8) or b
        }

        fun resolve(context: Context): ReplyTopologyPanelTheme {
            val nightMask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val dark = nightMask == Configuration.UI_MODE_NIGHT_YES
            return if (dark) {
                ReplyTopologyPanelTheme(
                    backgroundColor = 0xFF2A2B2E.toInt(),
                    strokeColor = 0xFF4A4B4E.toInt(),
                    primaryTextColor = 0xFFE8E8E8.toInt(),
                    secondaryTextColor = 0xFFB8BBC2.toInt(),
                    accentColor = 0xFFFB7299.toInt(),
                    trackColor = 0xFF7B7F89.toInt(),
                    selectedColor = 0x38FB7299,
                    rippleColor = 0x28FFFFFF,
                    errorColor = 0xFFFF8A80.toInt()
                )
            } else {
                ReplyTopologyPanelTheme(
                    backgroundColor = 0xFFFFFFFF.toInt(),
                    strokeColor = 0x29000000,
                    primaryTextColor = 0xFF1C1B1F.toInt(),
                    secondaryTextColor = 0xFF6D7078.toInt(),
                    accentColor = 0xFFFB7299.toInt(),
                    trackColor = 0xFF9A9DA5.toInt(),
                    selectedColor = 0x24FB7299,
                    rippleColor = 0x1F000000,
                    errorColor = 0xFFB3261E.toInt()
                )
            }
        }
    }
}

internal enum class ReplyTopologyPanelCloseReason {
    USER,
    REPLACED,
    HOST_DETACHED,
    PROGRAMMATIC
}

/**
 * 回调只传稳定 rpid 和 primitive 状态；实现方不得把行 View 或 RecyclerView position
 * 当作评论身份保存。
 */
internal interface ReplyTopologyPanelListener {
    fun onNodeSelected(rpid: Long) = Unit

    /**
     * 长按节点请求查看完整评论文本。anchor 为节点行视图（自由复制气泡的定位锚点），
     * text 为该节点当前绑定的完整纯文本。实现方负责弹出气泡并自行 fail-open。
     */
    fun onNodeFullTextRequested(anchor: android.view.View, text: CharSequence) = Unit
    fun onNodeVisibilityProbeRequested(rpid: Long) = Unit
    fun onNodeVisibilityForceRefreshRequested(rpid: Long) = Unit
    fun onNodeVisibilityAppealRequested(rpid: Long) = Unit
    fun onRetryRequested() = Unit
    fun onContinueRequested() = Unit
    fun onFullTreeRequested() = Unit
    fun onOpacityCommitted(opacity: Float) = Unit
    fun onPositionCommitted(position: ReplyTopologyPanelPosition) = Unit
    fun onClosed(reason: ReplyTopologyPanelCloseReason) = Unit
}
