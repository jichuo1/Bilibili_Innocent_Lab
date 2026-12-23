// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import com.bilab.plugin.api.spi.PluginCommentPageItem
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin deterministic feature extractor for MeguvizCAC `v2.5.0-ApexPrism-Zenith`,
 * aligned 1:1 with `v230_onnx_engine.py`, `v170_features.py`, `v11_features.py`, `v160_discourse_causal_ops.py`,
 * `train_v212_meta_v22_head.py`, and `meguviz_native/src/lib.rs`.
 *
 * All character indexing uses Unicode code points (UTF-32 semantics) so astral characters
 * (emojis, mathematical alphanumerics, CJK Extension B) match Python/Rust `len()` and offsets exactly.
 */
internal object CacV25FeatureExtractor {

    const val R0_B1 = 4096
    private const val R0_B2_LEGACY = 16384
    private const val R0_B3_LEGACY = 8192
    const val R0_MAX_CHARS = 192
    const val R0_HEAD_CHARS = 140
    const val R0_FEAT_DIM = 26 // 17 struct + 9 CharLM LLR
    const val STYLE_FEAT_DIM = 56
    const val M6_PH_DIM = 16
    const val M7_SURF_DIM = 8
    const val M7_UISR_DIM = 64
    const val QUOTE_SCOPE_DIM = 4
    const val TOK_SIDE_V25_DIM = 12
    const val TOK_SIDE_V320_DIM = 20
    const val META_V22_DIM = 32
    const val META_V24_DIM = 36
    const val META_V25_DIM = 40
    const val META_V22_GROUPS = 5

    data class CanonMeta(
        val hasReplyHdr: Float = 0.0f,
        val mentionCnt: Float = 0.0f,
        val homoglyphRatio: Float = 0.0f,
        val invisibleLog: Float = 0.0f,
        val astralMathRatio: Float = 0.0f,
        val bidiFlag: Float = 0.0f,
        val fullwidthRatio: Float = 0.0f,
        val astralEmojiLog: Float = 0.0f,
        val spoofAny: Float = 0.0f
    )

    data class R0BatchTensors(
        val batchSize: Int,
        val seqLen: Int,
        val c1: LongArray,
        val c2: LongArray,
        val c3: LongArray,
        val cm: FloatArray,
        val cf26: FloatArray,
        val m6Ph16: FloatArray,
        val m7Surf8: FloatArray,
        val m7Uisr64: FloatArray,
        val style56: FloatArray,
        val cleanTexts: Array<String>,
        val cleanCodePoints: Array<IntArray>,
        val fullTokenIds: Array<IntArray>,
        val fullTokenOffsets: Array<IntArray>,
        val fullEngramIds: Array<IntArray>,
        val charLmCaches: Array<CompactCharLmV180.FusedR0AndLocal?> = emptyArray()
    )

    data class MetaV22Batch(
        val meta32: FloatArray,     // [N * featDim] (32 for Meta-V2.2/2.3, 36 for V2.4, 40 for V2.5)
        val groupMask5: FloatArray, // [N * 5]
        val textLen: FloatArray,    // [N]
        val featDim: Int = META_V22_DIM
    )

    // -----------------------------------------------------------------------
    // 1. Deterministic Canonicalizer (canonicalize_v230 + canonicalize_zero_pii_v150)
    // -----------------------------------------------------------------------

    private const val T2S_SPACE_PAIRS =
        "萬:万 與:与 醜:丑 專:专 業:业 叢:丛 東:东 絲:丝 丟:丢 兩:两 嚴:严 喪:丧 個:个 豐:丰 臨:临 為:为 麗:丽 舉:举 麼:么 義:义 " +
            "烏:乌 樂:乐 喬:乔 習:习 鄉:乡 書:书 買:买 亂:乱 爭:争 於:于 虧:亏 雲:云 亞:亚 產:产 畝:亩 親:亲 億:亿 僅:仅 從:从 倉:仓 " +
            "儀:仪 們:们 價:价 眾:众 優:优 夥:伙 會:会 傘:伞 偉:伟 傳:传 傷:伤 倫:伦 偽:伪 體:体 餘:余 傭:佣 來:来 俠:侠 侶:侣 偵:侦 " +
            "側:侧 僑:侨 傑:杰 備:备 傢:家 債:债 傾:倾 僕:仆 儉:俭 償:偿 儲:储 兒:儿 兌:兑 黨:党 蘭:兰 關:关 興:兴 養:养 獸:兽 內:内 " +
            "岡:冈 冊:册 寫:写 軍:军 農:农 沖:冲 決:决 況:况 凍:冻 淨:净 淒:凄 準:准 涼:凉 減:减 湊:凑 幾:几 鳳:凤 憑:凭 凱:凯 擊:击 " +
            "鑿:凿 劃:划 劉:刘 則:则 剛:刚 創:创 刪:删 別:别 剎:刹 劑:剂 剝:剥 劇:剧 劍:剑 務:务 動:动 勵:励 勁:劲 勞:劳 勢:势 勸:劝 " +
            "勻:匀 區:区 醫:医 協:协 單:单 賣:卖 衛:卫 卻:却 廠:厂 廳:厅 歷:历 厲:厉 壓:压 厭:厌 廁:厕 參:参 發:发 變:变 敘:叙 葉:叶 " +
            "號:号 嘆:叹 嚇:吓 呂:吕 嗎:吗 聽:听 啟:启 吳:吴 吶:呐 員:员 嗚:呜 響:响 啞:哑 喚:唤 噴:喷 嗆:呛 噓:嘘 嘰:叽 嘩:哗 嘔:呕 " +
            "嘗:尝 囉:啰 團:团 園:园 圍:围 國:国 圖:图 圓:圆 聖:圣 場:场 壞:坏 塊:块 堅:坚 壇:坛 壩:坝 墳:坟 墜:坠 壘:垒 墊:垫 報:报 " +
            "塗:涂 塵:尘 牆:墙 壟:垄 斷:断 壯:壮 聲:声 處:处 備:备 複:复 夠:够 夢:梦 頭:头 誇:夸 夾:夹 奪:夺 奮:奋 獎:奖 奧:奥 妝:妆 " +
            "婦:妇 媽:妈 娛:娱 婁:娄 嬰:婴 孫:孙 學:学 實:实 寵:宠 審:审 宮:宫 寬:宽 賓:宾 寧:宁 寶:宝 對:对 尋:寻 導:导 壽:寿 將:将 " +
            "爾:尔 塵:尘 尷:尴 屍:尸 盡:尽 層:层 屆:届 屬:属 屢:屡 歲:岁 豈:岂 嶺:岭 峽:峡 島:岛 嶄:崭 嶼:屿 嶽:岳 鞏:巩 幣:币 " +
            "帥:帅 師:师 帳:帐 帶:带 幫:帮 幹:干 並:并 廣:广 莊:庄 慶:庆 廟:庙 龐:庞 廢:废 庫:库 開:开 異:异 棄:弃 張:张 彌:弥 彎:弯 " +
            "彈:弹 強:强 歸:归 當:当 錄:录 彙:汇 徑:径 後:后 復:复 徵:征 徹:彻 憶:忆 憂:忧 懷:怀 態:态 總:总 戀:恋 恆:恒 恥:耻 惡:恶 " +
            "惱:恼 悅:悦 懸:悬 悶:闷 驚:惊 憤:愤 慣:惯 慮:虑 慶:庆 憑:凭 憲:宪 應:应 懶:懒 懼:惧 戲:戏 戰:战 戶:户 撲:扑 執:执 擴:扩 " +
            "掃:扫 揚:扬 擾:扰 護:护 擔:担 擬:拟 攏:拢 揀:拣 擁:拥 攔:拦 擰:拧 撥:拨 擇:择 掛:挂 損:损 撿:捡 換:换 搗:捣 據:据 掙:挣 " +
            "搶:抢 攜:携 攝:摄 擺:摆 搖:摇 攤:摊 撐:撑 撥:拨 撫:抚 擋:挡 擠:挤 攪:搅 攬:揽 敵:敌 數:数 齋:斋 斬:斩 斷:断 無:无 舊:旧 " +
            "時:时 晉:晋 曬:晒 曉:晓 暫:暂 暢:畅 曆:历 曖:暧 曠:旷 書:书 會:会 術:术 機:机 殺:杀 雜:杂 權:权 條:条 來:来 楊:杨 傑:杰 " +
            "極:极 構:构 樞:枢 棗:枣 槍:枪 楓:枫 櫃:柜 標:标 棧:栈 棟:栋 欄:栏 樹:树 樣:样 檔:档 橋:桥 檢:检 榮:荣 樓:楼 橫:横 櫻:樱 " +
            "歡:欢 歐:欧 欽:钦 歎:叹 殘:残 殼:壳 毀:毁 氣:气 氫:氢 氧:氧 漢:汉 污:污 湯:汤 決:决 沖:冲 溝:沟 沒:没 況:况 淺:浅 漿:浆 " +
            "澆:浇 濁:浊 測:测 濟:济 瀏:浏 覽:览 渾:浑 濃:浓 塗:涂 湧:涌 濤:涛 漲:涨 涼:凉 淚:泪 淨:净 淺:浅 淵:渊 減:减 溫:温 濕:湿 " +
            "滯:滞 滾:滚 滿:满 漁:渔 漢:汉 漸:渐 潔:洁 潛:潜 潑:泼 潤:润 潰:溃 澀:涩 澤:泽 濫:滥 濱:滨 濺:溅 濾:滤 瀕:濒 灑:洒 灘:滩 " +
            "灣:湾 滅:灭 燈:灯 靈:灵 災:灾 燦:灿 爐:炉 點:点 煉:炼 熾:炽 爛:烂 煩:烦 燒:烧 熱:热 營:营 燭:烛 爺:爷 牽:牵 犧:牺 狀:状 " +
            "猶:犹 獨:独 狹:狭 獅:狮 獄:狱 獎:奖 獲:获 獵:猎 獸:兽 獻:献 環:环 現:现 瑣:琐 瑪:玛 產:产 電:电 畫:画 暢:畅 異:异 當:当 " +
            "疊:叠 療:疗 瘋:疯 瘡:疮 癌:癌 發:发 皺:皱 監:监 蓋:盖 盜:盗 盤:盘 盧:卢 眾:众 著:着 睜:睁 瞞:瞒 矚:瞩 矯:矫 礦:矿 碼:码 " +
            "磚:砖 確:确 碩:硕 禮:礼 禍:祸 禦:御 禪:禅 種:种 稱:称 稅:税 穩:稳 穀:谷 積:积 穎:颖 穫:获 窮:穷 窯:窑 窺:窥 豎:竖 競:竞 " +
            "筆:笔 筍:笋 篩:筛 籌:筹 簽:签 簡:简 節:节 範:范 築:筑 籃:篮 籠:笼 類:类 糧:粮 糾:纠 紅:红 約:约 級:级 紀:纪 純:纯 紙:纸 " +
            "紛:纷 緊:紧 細:细 紳:绅 紹:绍 終:终 組:组 結:结 絕:绝 絡:络 給:给 絨:绒 統:统 絲:丝 經:经 綜:综 綠:绿 維:维 綱:纲 網:网 " +
            "綿:绵 緒:绪 線:线 緝:辑 締:缔 緣:缘 編:编 緩:缓 緯:纬 練:练 緻:致 縛:缚 縫:缝 縮:缩 縱:纵 總:总 績:绩 繁:繁 織:织 繞:绕 " +
            "繪:绘 繳:缴 繼:继 續:续 纏:缠 纖:纤 纜:缆 羅:罗 罰:罚 罷:罢 罵:骂 義:义 翹:翘 聯:联 聰:聪 聲:声 職:职 聽:听 肅:肃 膽:胆 " +
            "脅:胁 脈:脉 腦:脑 脫:脱 脹:胀 腫:肿 腳:脚 腸:肠 膠:胶 膩:腻 臉:脸 臘:腊 臟:脏 臨:临 臺:台 與:与 興:兴 舉:举 舊:旧 艦:舰 " +
            "艱:艰 艷:艳 藝:艺 節:节 蘆:芦 蒼:苍 蘇:苏 榮:荣 藥:药 莊:庄 莖:茎 萊:莱 蓮:莲 獲:获 華:华 萬:万 葉:叶 著:着 蔥:葱 蔣:蒋 " +
            "蓋:盖 藍:蓝 蘊:蕴 蘋:苹 蘭:兰 處:处 虛:虚 虜:虏 號:号 虧:亏 蟲:虫 雖:虽 蝦:虾 蝕:蚀 螞:蚂 螢:萤 術:术 衛:卫 衝:冲 襲:袭 " +
            "裝:装 補:补 裡:里 製:制 複:复 褲:裤 覆:复 見:见 規:规 覓:觅 視:视 覽:览 覺:觉 觀:观 觸:触 計:计 訂:订 訊:讯 討:讨 訓:训 " +
            "託:托 記:记 訛:讹 訝:讶 訟:讼 訣:诀 訪:访 設:设 許:许 訴:诉 診:诊 註:注 証:证 評:评 詛:诅 詞:词 詠:咏 詢:询 試:试 詩:诗 " +
            "話:话 該:该 詳:详 誇:夸 認:认 誓:誓 誕:诞 誘:诱 語:语 誠:诚 誤:误 說:说 誰:谁 課:课 誼:谊 調:调 談:谈 請:请 論:论 諸:诸 " +
            "諾:诺 謀:谋 謂:谓 謎:谜 講:讲 謝:谢 謠:谣 謹:谨 證:证 識:识 譜:谱 警:警 譯:译 議:议 護:护 譽:誉 讀:读 變:变 讓:让 讚:赞 " +
            "豐:丰 豬:猪 貓:猫 貝:贝 貞:贞 負:负 財:财 貢:贡 貧:贫 貨:货 販:贩 貪:贪 貫:贯 責:责 貯:贮 貴:贵 買:买 貸:贷 費:费 貼:贴 " +
            "貽:贻 貿:贸 賀:贺 資:资 賈:贾 賊:贼 賓:宾 賞:赏 賢:贤 賣:卖 賤:贱 賦:赋 質:质 賬:账 賭:赌 賴:赖 賺:赚 購:购 賽:赛 贊:赞 " +
            "贈:赠 贏:赢 趕:赶 趨:趋 跡:迹 蹤:踪 躍:跃 車:车 軌:轨 軍:军 軒:轩 軟:软 軸:轴 較:较 載:载 輔:辅 輕:轻 輛:辆 輝:辉 輩:辈 " +
            "輪:轮 輯:辑 輸:输 轄:辖 轉:转 轟:轰 辭:辞 辦:办 辨:辨 辯:辩 農:农 邊:边 遼:辽 達:达 遷:迁 過:过 邁:迈 運:运 還:还 這:这 " +
            "進:进 遠:远 違:违 連:连 遲:迟 選:选 遜:逊 遞:递 週:周 適:适 遺:遗 邏:逻 郵:邮 鄰:邻 鄭:郑 鄉:乡 醬:酱 釀:酿 釋:释 針:针 " +
            "釘:钉 釣:钓 鈴:铃 鐵:铁 鉛:铅 銀:银 銅:铜 銘:铭 銳:锐 銷:销 鎖:锁 鍋:锅 鋒:锋 錯:错 錢:钱 錦:锦 錫:锡 鍵:键 鍾:钟 鎮:镇 " +
            "鏡:镜 鏈:链 鑑:鉴 長:长 門:门 閃:闪 閉:闭 問:问 閒:闲 間:间 悶:闷 鬧:闹 聞:闻 閱:阅 闊:阔 閣:阁 際:际 陸:陆 陳:陈 陰:阴 " +
            "陽:阳 隊:队 階:阶 隨:随 險:险 隱:隐 隻:只 雙:双 雜:杂 雞:鸡 離:离 難:难 雲:云 電:电 霧:雾 靈:灵 靜:静 鞏:巩 韓:韩 韻:韵 " +
            "響:响 頁:页 頂:顶 頃:顷 項:项 順:顺 須:须 預:预 頑:顽 頒:颁 頓:顿 頗:颇 領:领 頭:头 頻:频 顆:颗 題:题 額:额 顏:颜 願:愿 " +
            "顛:颠 類:类 顧:顾 顯:显 風:风 飄:飘 飛:飞 飢:饥 飯:饭 飲:饮 飾:饰 飽:饱 飼:饲 餅:饼 養:养 餘:余 館:馆 馬:马 馳:驰 驅:驱 " +
            "駁:驳 駐:驻 駝:驼 駕:驾 罵:骂 驕:骄 驗:验 驚:惊 驛:驿 驟:骤 鬥:斗 鬧:闹 鬱:郁 魚:鱼 魯:鲁 鮮:鲜 鯉:鲤 鯨:鲸 鳥:鸟 雞:鸡 " +
            "鳴:鸣 鴉:鸦 鴨:鸭 鴻:鸿 鵝:鹅 鶴:鹤 鷹:鹰 麗:丽 麥:麦 麵:面 麼:么 黃:黄 點:点 黨:党 齊:齐 齒:齿 齡:龄 龍:龙 龜:龟 " +
            "這:这 那:那 個:个 說:说 話:话 時:时 來:来 會:会 裡:里 國:国 發:发 對:对 學:学 動:动 經:经 過:过 種:种 現:现 實:实 點:点 " +
            "問:问 題:题 頭:头 業:业 機:机 無:无 從:从 關:关 進:进 當:当 體:体 產:产 開:开 長:长 與:与 電:电 樣:样 給:给 氣:气 覺:觉 " +
            "讓:让 變:变 記:记 認:认 愛:爱 條:条 網:网 視:视 評:评 論:论 區:区 觀:观 頻:频 畫:画 門:门 濕:湿 數:数 統:统 導:导 標:标 " +
            "準:准 級:级 層:层 構:构 環:环 場:场 際:际 歷:历 驗:验 證:证 規:规 節:节 選:选 結:结 斷:断 續:续 轉:转 達:达 運:运 傳:传 " +
            "聯:联 應:应 總:总 決:决 設:设 創:创 製:制 載:载 錄:录"

    private val T2S_BMP: CharArray = CharArray(65536).apply {
        for (tok in T2S_SPACE_PAIRS.split(' ')) {
            val sep = tok.indexOf(':')
            if (sep <= 0) continue
            val k = tok.substring(0, sep)
            val v = tok.substring(sep + 1)
            if (k.length == 1 && v.length == 1 && k[0] != v[0]) {
                this[k[0].code] = v[0]
            }
        }
    }

    // Desktop JVM needs UNICODE_CHARACTER_CLASS so \s and \b match Python/Rust regex.
    // Android ART's ICU regex engine already uses Unicode classes by default and throws
    // IllegalArgumentException if UNICODE_CHARACTER_CLASS is passed, so probe once safely.
    internal fun probeUnicodeClassFlag(
        compiler: (String, Int) -> Pattern = Pattern::compile
    ): Int = try {
        compiler("\\s", Pattern.UNICODE_CHARACTER_CLASS)
        Pattern.UNICODE_CHARACTER_CLASS
    } catch (_: IllegalArgumentException) {
        0
    }

    private val U_FLAGS: Int = probeUnicodeClassFlag()
    private val UI_FLAGS: Int = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE or U_FLAGS

    // Note for Android ICU regex compatibility: never place an unescaped `:` right after `[`
    // (`[:...]`) or right before `]` (`[...:]`), as ICU parses `[:...:]` as a POSIX/Unicode
    // property expression and throws PatternSyntaxException at runtime on Android ART.
    private val ZWC_RE = Pattern.compile("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u206f\\ufeff]")
    private val REPLY_WRAP_RE = Pattern.compile(
        "^(?:\\s*(?:<REPLY_HDR>|回[复覆]\\s*[：\\:]?\\s*(?:@[^\\s\\:：]{1,32}|<MENTION>|<@USER>|\\[@USER\\])\\s*[：\\:]?)\\s*)+",
        U_FLAGS
    )
    private val REPLY_HDR_V150_RE = Pattern.compile("^\\s*回[复覆]\\s*@[^\\s\\:：]+\\s*[：\\:]\\s*", U_FLAGS)
    private val INLINE_MENTION_V150_RE = Pattern.compile("@[^\\s,，。！!？?@\\:：()（）\\[\\]【】]+", U_FLAGS)
    private val REPLY_HDR_V07_RE = Pattern.compile("^\\s*回[复覆]\\s*@[^\\s\\:：]{1,36}\\s*[：\\:]\\s*", U_FLAGS)
    private val INLINE_MENTION_V07_RE = Pattern.compile("@[^\\s,，。！!？?@\\:：()（）\\[\\]【】]{1,32}", U_FLAGS)
    private val CONTACT_ID_PII_RE = Pattern.compile(
        "((?:加微|加v|vx|v信|薇信|威信|微信|绿泡泡|扣群|q群|qq群?|交流\\d*群|粉丝[群裙]|进[群裙]|君羊|小红书|xhs|助理(?:老师)?|微信号|扣扣|🐧|🛰️)\\s*[：\\:号是]?\\s*)[A-Za-z0-9_\\-]{5,20}",
        UI_FLAGS
    )

    private val BILI_EMOTE_V11_RE = Pattern.compile("\\[[^\\s\\[\\]]{1,24}\\]", U_FLAGS)
    private val KAOMOJI_V11_RE = Pattern.compile("[(\\[（【][^()\\n\\u4e00-\\u9fffA-Za-z0-9]{2,12}[)\\]）】]")
    private val CJK_SPACE_RE = Pattern.compile("[\\u4e00-\\u9fff][ \\t]+[\\u4e00-\\u9fff]")
    private val EMDASH_RE = Pattern.compile("——|—|–|--")
    private val BOOK_QUOTE_RE = Pattern.compile("《[^》]{1,40}》")
    private val SCORECARD_RE = Pattern.compile("\\d+(?:\\.\\d+)?\\s*/\\s*(?:10|5|100)|(?:评分|打分|星级|推荐度)", U_FLAGS)
    private val LIST_MARK_RE = Pattern.compile("(?:^|[\\n，。；;\\s])(?:[1-9][0-9]?[、\\.\\)）]|[①②③④⑤⑥⑦⑧⑨⑩]|[-•\\*]\\s+|#{1,4}\\s+)", U_FLAGS)
    private val SENT_SPLIT_RE = Pattern.compile("[。！？!?；;\\n]+")
    private val UPPER_TECH_RE = Pattern.compile("\\b[A-Z][A-Z0-9_]{1,12}\\b", U_FLAGS)
    private val MD_SCAFFOLD_RE = Pattern.compile(
        "(?:^|\\n)\\s*(?:#{1,4}\\s|\\*\\*.{2,24}\\*\\*[：\\:]?|首先|其次|再次|最后|总而言之|综上所述|值得注意的是|另一方面|第一[、.：\\:]|第二[、.：\\:]|第三[、.：\\:])",
        U_FLAGS
    )
    private val QUOTE_INTRO_RE = Pattern.compile(
        "(?:原文如下|引用一下|贴一段|复制一段|有人发了|AI生成的|大模型写的|ChatGPT说|DeepSeek说|机翻原文|原话是|评论区看到的)[：\\:]?\\s*[「『“\"《]?",
        U_FLAGS
    )
    private val QUOTE_SPAN_RE = Pattern.compile("[「『“\"《][^」』”\"》]{4,120}[」』”\"》]")
    private val LONG_QUOTE_SPAN_RE = Pattern.compile("(?:[「『“\"][^\\n」』”\"]{8,600}[」』”\"]|```[\\s\\S]{12,800}```)")
    private val PROMO_PRICE_RE = Pattern.compile("(?:券后|领[券劵]|券\\d+元|满\\d+减\\d+|到手价|史低|直降|百亿补贴|国补|秒杀价|折合|实付\\d+|神券|优惠[券劵]|返佣|蓝链|蓝色文字|小蓝字|置顶链接|评论区置顶|凑单|抄作业)")
    private val PROMO_MULTI_SKU_RE = Pattern.compile("(?:[|｜/]\\s*(?:券|满|到手|\\d+元|华为|小米|索尼|苹果|OPPO|vivo|红米|罗技))", U_FLAGS)
    private val PROMO_CTA_RE = Pattern.compile(
        "(?:关注一下|求关注|互关|互粉|点个关注|私信领|私信发|私信我|思信|滴我|回复[「“\"].{1,8}[」”\"]|免费领|戳我主页|看我主页|主页置顶|主页橱窗|简介自取|加微|加v|vx|薇信|威信|绿泡泡|扣群|粉丝[群裙]|进[群裙]|君羊|公[众粽]号|工种号|功重号|\\bgzh\\b|\\bxhs\\b|接单|代做|晚八点|手慢无|冲就完了|🛰️|🐧|🍠|<CONTACT_ID>)",
        UI_FLAGS
    )
    private val PROMO_SHILL_RE = Pattern.compile("(?:亲测有效|亲测好用|闭眼入|闭眼冲|无脑入|无脑冲|入手不亏|回购第|已经回购|不踩雷|早买早享受|吊打.{1,8}牌|性价比无敌|质感封神|良心推荐|强烈安利|真心安利|强烈建议入手)")
    private val PROMO_KEDAIBIAO_RE = Pattern.compile("(?:课代表|省流总结|空降\\s*\\d|免责声明.{0,12}AI|AI(?:辅助)?(?:生成|整理|提炼).{0,12}仅供)", U_FLAGS)
    private val PROMO_EN_SELF_RE = Pattern.compile("(?:check my channel|subscribe to my|please support|new to bilibili|my artwork|follow my channel)", UI_FLAGS)
    private val OPENSOURCE_URL_RE = Pattern.compile("(?:github\\.com|gitee\\.com|arxiv\\.org|huggingface\\.co|docs\\.python\\.org|pytorch\\.org|wikipedia\\.org|zhihu\\.com/question|stackoverflow\\.com|开源仓库|开源项目|官方文档)", UI_FLAGS)
    private val COMMERCE_URL_RE = Pattern.compile("(?:taobao\\.com|tmall\\.com|jd\\.com|pinduoduo\\.com|yangkeduo\\.com|goofish\\.com|1688\\.com|tb\\.cn|u\\.jd\\.com|pan\\.quark\\.cn|pan\\.baidu\\.com|拼多多|京东自营|淘宝搜|天猫超市|闲鱼同款)", UI_FLAGS)
    private val META_PUNCT_STRIP_RE = Pattern.compile("[\\s，。！？!?,\\.\\-—「」『』\\[\\]()（）~～:：;；\"'“”‘’·、/\\\\]+", U_FLAGS)
    private val V320_ENUM_MARKER_RE = Pattern.compile(
        "(?:^|[\\s\\n，。；])(?:\\d{1,2}[\\.、\\)]|[一二三四五六七八九十]+、|首先|其次|再次|最后|总结|综上|第一|第二|第三|此外|另外|核心|关键)",
        U_FLAGS
    )
    private val V320_CONTACT_MODEL_RE = Pattern.compile(
        "(?:私信|主页|置顶|vx|v❤|徽信|小绿书|矢口乎|扣1|领券|团购|合集|BV1[0-9A-Za-z]{6,}|https?://|[A-Za-z]{1,4}[-_]?\\d{2,5}[A-Za-z]?|\\d+(?:\\.\\d+)?(?:元|块|W|GB|TB|Hz))",
        UI_FLAGS
    )
    private val META_V24_CLAUSE_SPLIT_RE = Pattern.compile("[，,。！？!?;；：:\\n]+|\\s{1,}", U_FLAGS)

    fun canonicalizeV230(text: String?): String {
        var t = trimUnicodeWhitespace(text.orEmpty())
        t = ZWC_RE.matcher(t).replaceAll("")
        t = Normalizer.normalize(t, Normalizer.Form.NFKC)
        t = REPLY_WRAP_RE.matcher(t).replaceFirst("")
        t = translateT2S(t)
        t = canonicalizeZeroPiiV150(t, maxChars = 2048).first
        t = REPLY_WRAP_RE.matcher(t).replaceFirst("")
        return trimUnicodeWhitespace(t)
    }

    fun canonicalizeZeroPiiV150(text: String, maxChars: Int = 2048): Pair<String, CanonMeta> {
        val (cl, meta) = if ('@' in text) {
            var s = text
            val m1 = REPLY_HDR_V150_RE.matcher(s)
            if (m1.find()) {
                s = m1.replaceFirst("<REPLY_HDR> ")
            }
            if ('@' in s) {
                s = INLINE_MENTION_V150_RE.matcher(s).replaceAll("<MENTION>")
            }
            canonicalizeZeroPiiV07(s, maxChars)
        } else {
            canonicalizeZeroPiiV07(text, maxChars)
        }
        val cl2 = CONTACT_ID_PII_RE.matcher(cl).replaceAll("$1<CONTACT_ID>")
        return cl2 to meta
    }

    private fun canonicalizeZeroPiiV07(text: String, maxChars: Int): Pair<String, CanonMeta> {
        val lim = maxChars * 2
        var raw = takeCodePoints(text, lim)
        var hasReplyHdr = 0.0f
        var mentionCnt = 0
        if ('@' in raw) {
            val rm = REPLY_HDR_V07_RE.matcher(raw)
            if (rm.find()) {
                hasReplyHdr = 1.0f
                raw = rm.replaceFirst("<REPLY_HDR> ")
            }
            val mm = INLINE_MENTION_V07_RE.matcher(raw)
            val sb = StringBuffer()
            while (mm.find()) {
                mentionCnt++
                mm.appendReplacement(sb, "<MENTION>")
            }
            if (mentionCnt > 0) {
                mm.appendTail(sb)
                raw = sb.toString()
            }
        }

        val cps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(raw)
        var hasLatinOrCjk = false
        var cyrGrkTotal = 0
        for (cp in cps) {
            if ((cp in 0x0041..0x005A) || (cp in 0x0061..0x007A) || (cp in 0x4E00..0x9FFF)) {
                hasLatinOrCjk = true
            } else if ((cp in 0x0400..0x052F) || (cp in 0x0370..0x03FF)) {
                cyrGrkTotal++
            }
        }
        val mixedScript = hasLatinOrCjk && cyrGrkTotal > 0

        val out = StringBuilder(raw.length)
        var outItems = 0
        var invisibleCnt = 0
        var bidiFlag = 0.0f
        var astralMathCnt = 0
        var homoglyphCnt = 0
        var cjkCompatCnt = 0
        var fullwidthCnt = 0
        var astralEmojiCnt = 0
        var visLen = 0

        for (cp in cps) {
            if (isBidiOverride(cp)) {
                bidiFlag = 1.0f
                invisibleCnt++
                continue
            }
            if (isZeroWidth(cp)) {
                invisibleCnt++
                continue
            }
            val ma = foldMathAlphanum(cp)
            if (ma != 0) {
                astralMathCnt++
                out.appendCodePoint(ma)
                outItems++
                visLen++
                continue
            }
            if (cp in 0xFF01..0xFF5E) {
                fullwidthCnt++
                out.appendCodePoint(cp - 0xFEE0)
                outItems++
                visLen++
                continue
            }
            if ((cp in 0x2F00..0x2FD5) || (cp in 0xF900..0xFAFF) || (cp in 0x2F800..0x2FA1F)) {
                cjkCompatCnt++
                val nfkc = Normalizer.normalize(ZeroUnkWordPieceTokenizerV210.codePointToString(cp), Normalizer.Form.NFKC)
                out.append(nfkc)
                outItems++
                visLen++
                continue
            }
            if (mixedScript) {
                val mapped = confusableLatin(cp)
                if (mapped != 0) {
                    homoglyphCnt++
                    out.appendCodePoint(mapped)
                    outItems++
                    visLen++
                    continue
                }
            }
            if (cp > 0xFFFF) {
                astralEmojiCnt++
                out.appendCodePoint(cp)
                outItems++
                visLen++
                continue
            }
            out.appendCodePoint(cp)
            outItems++
            visLen++
            if (outItems >= maxChars) break
        }

        val clean = trimUnicodeWhitespace(out.toString())
        val denom = max(1, visLen).toDouble()
        val spoofAny = if (homoglyphCnt > 0 || invisibleCnt > 0 || astralMathCnt > 0 || bidiFlag > 0.0f || cjkCompatCnt > 0) 1.0f else 0.0f
        val meta = CanonMeta(
            hasReplyHdr = hasReplyHdr,
            mentionCnt = mentionCnt.toFloat(),
            homoglyphRatio = min(1.0, ((homoglyphCnt + cjkCompatCnt).toDouble() / denom) * 5.0).toFloat(),
            invisibleLog = min(1.0, ln(1.0 + invisibleCnt.toDouble()) / 3.0).toFloat(),
            astralMathRatio = min(1.0, (astralMathCnt.toDouble() / denom) * 4.0).toFloat(),
            bidiFlag = bidiFlag,
            fullwidthRatio = min(1.0, (fullwidthCnt.toDouble() / denom) * 3.0).toFloat(),
            astralEmojiLog = min(1.0, ln(1.0 + astralEmojiCnt.toDouble()) / 3.0).toFloat(),
            spoofAny = spoofAny
        )
        return clean to meta
    }

    // -----------------------------------------------------------------------
    // 2. Full R0 + Sidecar + Style56 + Tokenization Batch Extraction
    // -----------------------------------------------------------------------

    fun extractR0AndBaseBatch(
        rawCleanTexts: List<String>,
        tokenizer: ZeroUnkWordPieceTokenizerV210,
        charLm: CompactCharLmV180?,
        maxLen: Int,
        headLen: Int,
        engramBuckets: Int,
        r0B2: Int,
        r0B3: Int
    ): R0BatchTensors {
        val bs = rawCleanTexts.size
        // Match _collate_v180_cpu -> canonicalize_with_spoof_batch(sub_cl, max_chars=2048)
        val cleanTexts = Array(bs) { i -> canonicalizeZeroPiiV150(rawCleanTexts[i], 2048).first }
        val cleanCps = Array(bs) { i -> ZeroUnkWordPieceTokenizerV210.stringToCodePoints(cleanTexts[i]) }

        // Tokenize with Head + Tail truncation matching encode_bpe_head_tail_with_offsets_v150
        val inner = max(2, maxLen - 2)
        val hCap = min(headLen, inner - 8)
        val tCap = inner - hCap

        val fullTokenIds = Array(bs) { IntArray(0) }
        val fullTokenOffsets = Array(bs) { IntArray(0) }
        val fullEngramIds = Array(bs) { IntArray(0) }
        val bpeLens = IntArray(bs)

        for (i in 0 until bs) {
            val enc = tokenizer.encodeWithOffsets(cleanTexts[i])
            val rawIds = enc.ids
            val rawOffs = enc.offsets
            val idsBody: IntArray
            val offsBody: IntArray
            if (rawIds.size > inner) {
                idsBody = IntArray(inner)
                offsBody = IntArray(inner * 2)
                System.arraycopy(rawIds, 0, idsBody, 0, hCap)
                System.arraycopy(rawIds, rawIds.size - tCap, idsBody, hCap, tCap)
                System.arraycopy(rawOffs, 0, offsBody, 0, hCap * 2)
                System.arraycopy(rawOffs, (rawIds.size - tCap) * 2, offsBody, hCap * 2, tCap * 2)
            } else {
                idsBody = rawIds
                offsBody = rawOffs
            }
            val nFull = idsBody.size + 2
            val fIds = IntArray(nFull)
            val fOffs = IntArray(nFull * 2)
            fIds[0] = tokenizer.bosId
            fOffs[0] = -1
            fOffs[1] = -1
            if (idsBody.isNotEmpty()) {
                System.arraycopy(idsBody, 0, fIds, 1, idsBody.size)
                System.arraycopy(offsBody, 0, fOffs, 2, offsBody.size)
            }
            fIds[nFull - 1] = tokenizer.eosId
            fOffs[(nFull - 1) * 2] = -1
            fOffs[(nFull - 1) * 2 + 1] = -1

            fullTokenIds[i] = fIds
            fullTokenOffsets[i] = fOffs
            fullEngramIds[i] = makeEngramBigramIds(fIds, engramBuckets)
            bpeLens[i] = nFull
        }

        // R0 char 1/2/3-gram hashes + 26-d (17 struct + 9 CharLM)
        val r0BodyCap = max(8, R0_MAX_CHARS - 2)
        val r0HCap = min(R0_HEAD_CHARS, r0BodyCap - 4)
        val r0TCap = r0BodyCap - r0HCap
        val trimmedList = Array(bs) { i ->
            val cps = cleanCps[i]
            if (cps.size > r0BodyCap) {
                val dst = IntArray(r0BodyCap)
                System.arraycopy(cps, 0, dst, 0, r0HCap)
                System.arraycopy(cps, cps.size - r0TCap, dst, r0HCap, r0TCap)
                dst
            } else {
                cps
            }
        }
        var ml = 8
        for (i in 0 until bs) {
            val l = trimmedList[i].size + 2
            if (l > ml) ml = l
        }

        val c1 = LongArray(bs * ml)
        val c2 = LongArray(bs * ml)
        val c3 = LongArray(bs * ml)
        val cm = FloatArray(bs * ml)
        val cf26 = FloatArray(bs * R0_FEAT_DIM)
        val m6Ph16 = FloatArray(bs * M6_PH_DIM)
        val m7Surf8 = FloatArray(bs * M7_SURF_DIM)
        val m7Uisr64 = FloatArray(bs * M7_UISR_DIM)
        val style56 = FloatArray(bs * STYLE_FEAT_DIM)
        val charLmCaches = arrayOfNulls<CompactCharLmV180.FusedR0AndLocal>(bs)

        val b1Mod = (R0_B1 - 1).toUInt()
        val isExpanded = r0B2 != R0_B2_LEGACY || r0B3 != R0_B3_LEGACY
        val b2ModLegacy = (R0_B2_LEGACY - 1).toUInt()
        val b3ModLegacy = (R0_B3_LEGACY - 1).toUInt()
        val b2ModExp = max(2, r0B2 - 1).toLong()
        val b3ModExp = max(2, r0B3 - 1).toLong()

        for (i in 0 until bs) {
            val trimmed = trimmedList[i]
            val l = trimmed.size + 2
            val codes = UIntArray(l)
            codes[0] = 2u
            for (k in trimmed.indices) {
                codes[k + 1] = trimmed[k].toUInt()
            }
            codes[l - 1] = 3u

            val rowBase = i * ml
            for (k in 0 until l) {
                cm[rowBase + k] = 1.0f
                val u1 = (((codes[k] * 2654435761u) shr 20) % b1Mod) + 1u
                c1[rowBase + k] = (u1.toLong() % R0_B1.toLong())
            }
            if (isExpanded) {
                for (k in 0 until l) {
                    val a = c1[rowBase + k]
                    val b = if (k + 1 < l) c1[rowBase + k + 1] else 0L
                    val c = if (k + 2 < l) c1[rowBase + k + 2] else 0L
                    val h2 = ((a * 1315423911L) xor (b * 2654435761L)) and 0x7FFF_FFFFL
                    val h3 = ((a * 73856093L) xor (b * 19349663L) xor (c * 83492791L)) and 0x7FFF_FFFFL
                    c2[rowBase + k] = ((h2 % b2ModExp) + 1L) % r0B2.toLong()
                    c3[rowBase + k] = ((h3 % b3ModExp) + 1L) % r0B3.toLong()
                }
            } else {
                if (l >= 2) {
                    var lastU2 = 1L
                    for (k in 0 until l - 1) {
                        val h2 = (codes[k] * 1315423911u) xor (codes[k + 1] * 2654435761u)
                        lastU2 = (((h2 shr 18) % b2ModLegacy) + 1u).toLong() % r0B2.toLong()
                        c2[rowBase + k] = lastU2
                    }
                    c2[rowBase + l - 1] = lastU2
                }
                if (l >= 3) {
                    var lastU3 = 1L
                    for (k in 0 until l - 2) {
                        val h3 = (codes[k] * 1315423911u) xor
                            (codes[k + 1] * 2654435761u) xor
                            (codes[k + 2] * 2246822519u)
                        lastU3 = (((h3 shr 19) % b3ModLegacy) + 1u).toLong() % r0B3.toLong()
                        c3[rowBase + k] = lastU3
                    }
                    c3[rowBase + l - 2] = lastU3
                    c3[rowBase + l - 1] = lastU3
                } else {
                    for (k in 0 until l) {
                        c3[rowBase + k] = c1[rowBase + k] % r0B3.toLong()
                    }
                }
            }

            // 17-d R0 structural scalars + fused single-pass CharLM (9-d LLR + m6_ph16 + local 8ch cache)
            fillR0Struct17(cleanTexts[i], cleanCps[i], cf26, i * R0_FEAT_DIM)
            val ph16: FloatArray
            if (charLm != null) {
                val fused = charLm.extractFusedR0AndLocal(cleanCps[i])
                charLmCaches[i] = fused
                System.arraycopy(fused.lm9, 0, cf26, i * R0_FEAT_DIM + 17, 9)
                ph16 = fused.ph16
            } else {
                ph16 = defaultPh16()
            }
            System.arraycopy(ph16, 0, m6Ph16, i * M6_PH_DIM, M6_PH_DIM)
            fillUisrAndSurf(
                cleanTexts[i], cleanCps[i], bpeLens[i].toFloat(),
                m7Surf8, i * M7_SURF_DIM,
                m7Uisr64, i * M7_UISR_DIM
            )
            // Mirror cov_ge3 and cov_voc from m6_ph16[8..9] into m7_surf8[6..7]
            m7Surf8[i * M7_SURF_DIM + 6] = sanitizeFinite(ph16[8], 0.0f, 4.0f)
            m7Surf8[i * M7_SURF_DIM + 7] = sanitizeFinite(ph16[9], 0.0f, 4.0f)

            // 56-d macro-stylometry + promo clues
            val st = extractStyle56d(cleanTexts[i])
            System.arraycopy(st, 0, style56, i * STYLE_FEAT_DIM, STYLE_FEAT_DIM)
        }

        return R0BatchTensors(
            batchSize = bs,
            seqLen = ml,
            c1 = c1,
            c2 = c2,
            c3 = c3,
            cm = cm,
            cf26 = cf26,
            m6Ph16 = m6Ph16,
            m7Surf8 = m7Surf8,
            m7Uisr64 = m7Uisr64,
            style56 = style56,
            cleanTexts = cleanTexts,
            cleanCodePoints = cleanCps,
            fullTokenIds = fullTokenIds,
            fullTokenOffsets = fullTokenOffsets,
            fullEngramIds = fullEngramIds,
            charLmCaches = charLmCaches
        )
    }

    private fun fillR0Struct17(clean: String, cps: IntArray, dst: FloatArray, offset: Int) {
        val lf = max(1, cps.size)
        val lb = max(1, min(512, cps.size))
        val invL = 1.0 / lb.toDouble()

        var cjk = 0
        var alnum = 0
        var digits = 0
        var spaces = 0
        var newlines = 0
        var cnComma = 0
        var cnPeriod = 0
        var cnColon = 0
        var cnSemi = 0
        var emdash = 0
        var quoteCn = 0
        var bracketEmo = 0
        var qmark = 0
        var exclam = 0
        val uniqSet = HashSet<Int>(min(lb, 256))

        if (cps.isEmpty()) {
            uniqSet.add(0)
        } else {
            for (k in 0 until lb) {
                val cp = cps[k]
                uniqSet.add(cp)
                if (cp in 0x4E00..0x9FFF) cjk++
                if (cp in 48..57) {
                    digits++
                    alnum++
                } else if ((cp in 65..90) || (cp in 97..122)) {
                    alnum++
                }
                when (cp) {
                    32, 9 -> spaces++
                    10 -> newlines++
                    0xFF0C, 44 -> cnComma++
                    0x3002 -> cnPeriod++
                    0xFF1A, 58 -> cnColon++
                    0xFF1B, 59 -> cnSemi++
                    0x2014, 0x2015 -> emdash++
                    0x300C, 0x300D, 0x201C, 0x201D -> quoteCn++
                    91 -> bracketEmo++
                    63, 0xFF1F -> qmark++
                    33, 0xFF01 -> exclam++
                }
            }
        }
        val endsPer = if (trimUnicodeWhitespace(clean).endsWith('。')) 1.0f else 0.0f
        val support = countDistinctSupportPairs(cps, 256)

        dst[offset + 0] = (ln(1.0 + lf.toDouble()) / 6.0).toFloat()
        dst[offset + 1] = (cjk.toDouble() * invL).toFloat()
        dst[offset + 2] = (alnum.toDouble() * invL).toFloat()
        dst[offset + 3] = (digits.toDouble() * invL).toFloat()
        dst[offset + 4] = (spaces.toDouble() * invL).toFloat()
        dst[offset + 5] = min(1.0, newlines.toDouble() / 6.0).toFloat()
        dst[offset + 6] = min(1.0, cnComma.toDouble() * invL * 10.0).toFloat()
        dst[offset + 7] = min(1.0, cnPeriod.toDouble() * invL * 10.0).toFloat()
        dst[offset + 8] = min(1.0, cnColon.toDouble() * 0.25).toFloat()
        dst[offset + 9] = min(1.0, cnSemi.toDouble() * 0.25).toFloat()
        dst[offset + 10] = min(1.0, emdash.toDouble() * 0.25).toFloat()
        dst[offset + 11] = min(1.0, quoteCn.toDouble() * 0.25).toFloat()
        dst[offset + 12] = min(1.0, bracketEmo.toDouble() * 0.25).toFloat()
        dst[offset + 13] = min(1.0, (qmark + exclam).toDouble() * invL * 10.0).toFloat()
        dst[offset + 14] = endsPer
        dst[offset + 15] = (uniqSet.size.toDouble() * invL).toFloat()
        dst[offset + 16] = min(3.0, support / 32.0).toFloat()
    }

    private fun countDistinctSupportPairs(cps: IntArray, maxChars: Int): Double {
        val lim = min(cps.size, maxChars)
        if (lim < 2) return 0.0
        val pairs = HashSet<Long>(min(lim, 128))
        var prev = cps[0]
        var prevOk = Character.isLetterOrDigit(prev)
        for (i in 1 until lim) {
            val cur = cps[i]
            val ok = Character.isLetterOrDigit(cur)
            if (prevOk && ok) {
                pairs.add((prev.toLong() shl 24) or (cur.toLong() and 0xFFFFFFL))
            }
            prev = cur
            prevOk = ok
        }
        return pairs.size.toDouble()
    }

    // -----------------------------------------------------------------------
    // 3. v1.7.0 M7 Surface (8-d) & UISR (64-d)
    // -----------------------------------------------------------------------

    private fun fillUisrAndSurf(
        clean: String,
        cps: IntArray,
        bpeLen: Float,
        surfDst: FloatArray,
        surfOff: Int,
        uisrDst: FloatArray,
        uisrOff: Int
    ) {
        val n = min(cps.size, 2048)
        if (n == 0) return

        val invN = 1.0 / n.toDouble()
        val counts = IntArray(4)
        val firstPos = DoubleArray(4) { 1.0 }
        val lastPos = DoubleArray(4) { 0.0 }
        val headC = IntArray(4)
        val midC = IntArray(4)
        val tailC = IntArray(4)
        val runSum = IntArray(4)
        val runCnt = IntArray(4)
        val runMax = IntArray(4)
        val transOut = IntArray(4)

        var nDigit = 0
        var nSpace = 0
        var nPunct = 0
        var nUpper = 0
        var nLatinAscii = 0
        var nNl = 0
        var punctRuns = 0
        var inPunctRun = false
        var uniqMod64 = 0L

        var prevB = -1
        var curRun = 0
        var nSwitches = 0
        var allRunsSum = 0
        var allRunsCnt = 0
        var allRunsMax = 0
        val t1 = n / 3
        val t2 = (2 * n) / 3

        for (i in 0 until n) {
            val cp = cps[i]
            val b = uisrScriptBucket(cp)
            counts[b]++
            val posF = i.toDouble() * invN
            if (posF < firstPos[b]) firstPos[b] = posF
            if (posF > lastPos[b]) lastPos[b] = posF
            when {
                i < t1 -> headC[b]++
                i < t2 -> midC[b]++
                else -> tailC[b]++
            }
            if (b == prevB) {
                curRun++
            } else {
                if (prevB >= 0) {
                    runSum[prevB] += curRun
                    runCnt[prevB]++
                    if (curRun > runMax[prevB]) runMax[prevB] = curRun
                    allRunsSum += curRun
                    allRunsCnt++
                    if (curRun > allRunsMax) allRunsMax = curRun
                    transOut[prevB]++
                    nSwitches++
                }
                prevB = b
                curRun = 1
            }

            uniqMod64 = uniqMod64 or (1L shl (cp and 63))
            when {
                cp in 0x30..0x39 -> {
                    nDigit++
                    inPunctRun = false
                }
                isPythonWhitespace(cp) -> {
                    nSpace++
                    if (cp == 10) nNl++
                    inPunctRun = false
                }
                (cp in 0x41..0x5A) || (cp in 0x61..0x7A) -> {
                    nLatinAscii++
                    if (cp in 0x41..0x5A) nUpper++
                    inPunctRun = false
                }
                b == 3 -> {
                    nPunct++
                    if (!inPunctRun) {
                        punctRuns++
                        inPunctRun = true
                    }
                }
                else -> inPunctRun = false
            }
        }
        if (prevB >= 0) {
            runSum[prevB] += curRun
            runCnt[prevB]++
            if (curRun > runMax[prevB]) runMax[prevB] = curRun
            allRunsSum += curRun
            allRunsCnt++
            if (curRun > allRunsMax) allRunsMax = curRun
        }

        val rH = counts[0].toDouble() * invN
        val rL = counts[1].toDouble() * invN
        val rK = counts[2].toDouble() * invN
        val rO = counts[3].toDouble() * invN
        val logL = ln(1.0 + n.toDouble()) / 6.0
        val fert = bpeLen.toDouble() / max(1.0, n.toDouble())

        surfDst[surfOff + 0] = sanitizeFinite(rH.toFloat(), 0.0f, 4.0f)
        surfDst[surfOff + 1] = sanitizeFinite(rL.toFloat(), 0.0f, 4.0f)
        surfDst[surfOff + 2] = sanitizeFinite(rK.toFloat(), 0.0f, 4.0f)
        surfDst[surfOff + 3] = sanitizeFinite(rO.toFloat(), 0.0f, 4.0f)
        surfDst[surfOff + 4] = sanitizeFinite(logL.toFloat(), 0.0f, 4.0f)
        surfDst[surfOff + 5] = sanitizeFinite(min(4.0, max(0.0, fert)).toFloat(), 0.0f, 4.0f)

        val nBytes = if (cps.size <= 2048) {
            clean.toByteArray(StandardCharsets.UTF_8).size
        } else {
            takeCodePoints(clean, 2048).toByteArray(StandardCharsets.UTF_8).size
        }
        val meanRun = (allRunsSum.toDouble() / max(1, allRunsCnt).toDouble()) * invN
        val maxRun = allRunsMax.toDouble() * invN

        uisrDst[uisrOff + 0] = rH.toFloat()
        uisrDst[uisrOff + 1] = rL.toFloat()
        uisrDst[uisrOff + 2] = rK.toFloat()
        uisrDst[uisrOff + 3] = rO.toFloat()
        uisrDst[uisrOff + 4] = (nDigit.toDouble() * invN).toFloat()
        uisrDst[uisrOff + 5] = (nSpace.toDouble() * invN).toFloat()
        uisrDst[uisrOff + 6] = (nPunct.toDouble() * invN).toFloat()
        uisrDst[uisrOff + 7] = (nUpper.toDouble() / max(1.0, nLatinAscii.toDouble())).toFloat()
        uisrDst[uisrOff + 8] = min(1.5, (nBytes.toDouble() * invN) / 4.0).toFloat()
        uisrDst[uisrOff + 9] = (java.lang.Long.bitCount(uniqMod64).toDouble() / 64.0).toFloat()
        uisrDst[uisrOff + 10] = logL.toFloat()
        uisrDst[uisrOff + 11] = min(1.0, meanRun).toFloat()
        uisrDst[uisrOff + 12] = min(1.0, maxRun).toFloat()
        uisrDst[uisrOff + 13] = (nSwitches.toDouble() / max(1.0, (n - 1).toDouble())).toFloat()
        uisrDst[uisrOff + 14] = (punctRuns.toDouble() * invN).toFloat()
        uisrDst[uisrOff + 15] = (nNl.toDouble() * invN).toFloat()

        val nH = max(1, t1).toDouble()
        val nM = max(1, t2 - t1).toDouble()
        val nT = max(1, n - t2).toDouble()
        for (b in 0 until 4) {
            val off = uisrOff + 16 + b * 12
            val cnt = counts[b]
            if (cnt == 0) continue
            val meanR = (runSum[b].toDouble() / max(1, runCnt[b]).toDouble()) * invN
            val maxR = runMax[b].toDouble() * invN
            val hf = headC[b].toDouble() / nH
            val mf = midC[b].toDouble() / nM
            val tf = tailC[b].toDouble() / nT
            val mu3 = (hf + mf + tf) / 3.0
            val var3 = ((hf - mu3) * (hf - mu3) + (mf - mu3) * (mf - mu3) + (tf - mu3) * (tf - mu3)) / 3.0
            uisrDst[off + 0] = (cnt.toDouble() * invN).toFloat()
            uisrDst[off + 1] = (ln(1.0 + cnt.toDouble()) / 6.0).toFloat()
            uisrDst[off + 2] = min(1.0, meanR).toFloat()
            uisrDst[off + 3] = min(1.0, maxR).toFloat()
            uisrDst[off + 4] = firstPos[b].toFloat()
            uisrDst[off + 5] = lastPos[b].toFloat()
            uisrDst[off + 6] = max(0.0, lastPos[b] - firstPos[b]).toFloat()
            uisrDst[off + 7] = (transOut[b].toDouble() / max(1.0, cnt.toDouble())).toFloat()
            uisrDst[off + 8] = hf.toFloat()
            uisrDst[off + 9] = mf.toFloat()
            uisrDst[off + 10] = tf.toFloat()
            uisrDst[off + 11] = var3.toFloat()
        }
        for (k in 0 until M7_UISR_DIM) {
            uisrDst[uisrOff + k] = sanitizeFinite(uisrDst[uisrOff + k], 0.0f, 4.0f)
        }
    }

    private fun uisrScriptBucket(cp: Int): Int = when {
        (cp in 0x4E00..0x9FFF) || (cp in 0x3400..0x4DBF) || (cp in 0x20000..0x2A6DF) -> 0
        (cp in 0x41..0x5A) || (cp in 0x61..0x7A) || (cp in 0x00C0..0x024F) -> 1
        (cp in 0x3040..0x30FF) || (cp in 0x31F0..0x31FF) -> 2
        else -> 3
    }

    // -----------------------------------------------------------------------
    // 4. 56-d Length-Invariant Macro-Stylometry & Commercial Clues (`style56`)
    // -----------------------------------------------------------------------

    fun extractStyle56d(rawClean: String): FloatArray {
        val (clean, meta) = canonicalizeZeroPiiV150(rawClean, maxChars = 8192)
        val cleanCharLen = clean.codePointCount(0, clean.length)

        var emoteCnt = 0
        val cleanNoEmote = if ('[' in clean) {
            val m = BILI_EMOTE_V11_RE.matcher(clean)
            val sb = StringBuffer()
            while (m.find()) {
                emoteCnt++
                m.appendReplacement(sb, "")
            }
            if (emoteCnt > 0) {
                m.appendTail(sb)
                sb.toString()
            } else {
                clean
            }
        } else {
            clean
        }

        // Paragraph structure
        val pLens = ArrayList<Int>(8)
        for (seg in cleanNoEmote.split('\n')) {
            val tr = trimUnicodeWhitespace(seg)
            if (tr.isNotEmpty()) {
                pLens += tr.codePointCount(0, tr.length)
            }
        }
        val nParas = max(1, pLens.size)
        if (pLens.isEmpty()) {
            pLens += max(1, cleanNoEmote.codePointCount(0, cleanNoEmote.length))
        }
        val pMean = pLens.sum().toDouble() / pLens.size.toDouble()
        var pVarSum = 0.0
        for (x in pLens) {
            val d = x.toDouble() - pMean
            pVarSum += d * d
        }
        val pStd = sqrt(pVarSum / pLens.size.toDouble())
        val paraLenCv = if (nParas >= 2) min(2.0, pStd / (pMean + 1e-3)) else 0.0

        // Quote coverage ratio (in Unicode code points)
        var quotedChars = 0
        var foundLong = false
        val lm = LONG_QUOTE_SPAN_RE.matcher(clean)
        while (lm.find()) {
            foundLong = true
            quotedChars += clean.codePointCount(lm.start(), lm.end())
        }
        if (!foundLong) {
            val qm = QUOTE_SPAN_RE.matcher(clean)
            while (qm.find()) {
                quotedChars += clean.codePointCount(qm.start(), qm.end())
            }
        }
        val quoteRatio = min(1.0, quotedChars.toDouble() / max(1, cleanCharLen).toDouble())

        // NFKC + whitespace collapse
        val nfkc = Normalizer.normalize(cleanNoEmote, Normalizer.Form.NFKC)
        val norm = collapseUnicodeWhitespace(nfkc)
        val normCps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(norm)
        val nCh = max(1, normCps.size)
        val per100 = nCh.toDouble() / 100.0 + 0.5

        var compactBuf = IntArray(nCh)
        var compactLen = 0
        for (cp in normCps) {
            if (!isPythonWhitespace(cp)) {
                if (cp < 0x80) {
                    if (compactLen == compactBuf.size) compactBuf = compactBuf.copyOf(compactBuf.size * 2)
                    compactBuf[compactLen++] = if (cp in 'A'.code..'Z'.code) cp + 32 else cp
                } else if (cp >= 0x3000 && cp <= 0x9FFF) {
                    if (compactLen == compactBuf.size) compactBuf = compactBuf.copyOf(compactBuf.size * 2)
                    compactBuf[compactLen++] = cp
                } else {
                    val lowerStr = ZeroUnkWordPieceTokenizerV210.codePointToString(cp).lowercase(Locale.ROOT)
                    var k = 0
                    while (k < lowerStr.length) {
                        val lcp = lowerStr.codePointAt(k)
                        if (compactLen == compactBuf.size) compactBuf = compactBuf.copyOf(compactBuf.size * 2)
                        compactBuf[compactLen++] = lcp
                        k += Character.charCount(lcp)
                    }
                }
            }
        }
        val compact = if (compactLen == compactBuf.size) compactBuf else compactBuf.copyOf(compactLen)

        // UTF-8 byte Shannon entropy
        val rawBytes = norm.toByteArray(StandardCharsets.UTF_8)
        val nB = max(1, rawBytes.size)
        val bCounts = IntArray(256)
        for (b in rawBytes) bCounts[b.toInt() and 0xFF]++
        val invNb = 1.0 / nB.toDouble()
        var entropy = 0.0
        for (cnt in bCounts) {
            if (cnt > 0) {
                val p = cnt.toDouble() * invNb
                entropy -= p * (ln(p) / LN_2)
            }
        }

        // Script ratios & switches
        var cjk = 0
        var asciiA = 0
        var digits = 0
        var kana = 0
        var hangul = 0
        var switches = 0
        var prevB = 0
        for (cp in normCps) {
            val b = styleScriptBucket(cp)
            when (b) {
                1 -> cjk++
                2 -> asciiA++
                3 -> digits++
                4 -> kana++
                5 -> hangul++
            }
            if ((b == 1 || b == 2 || b == 4 || b == 5) &&
                (prevB == 1 || prevB == 2 || prevB == 4 || prevB == 5) &&
                b != prevB
            ) {
                switches++
            }
            if (b != 0) prevB = b
        }

        val (mattr64, mattrStd) = computeMattr64(compact)
        val rep4Ratio = computeRepeat4GramRatio(compact)
        val htDrift = computeHeadTailLexDrift(compact)

        val cjkSpaces = countMatches(CJK_SPACE_RE, cleanNoEmote)
        val emdashes = countMatches(EMDASH_RE, norm)
        val colons = countChar(norm, ':') + countChar(norm, '：')
        val bookQuotes = countMatches(BOOK_QUOTE_RE, norm)
        val scorecards = countMatches(SCORECARD_RE, norm)
        val listMarks = countMatches(LIST_MARK_RE, cleanNoEmote)
        val mdScaffolds = countMatches(MD_SCAFFOLD_RE, cleanNoEmote)
        val kaomojis = countMatches(KAOMOJI_V11_RE, cleanNoEmote)
        val upperTech = countMatches(UPPER_TECH_RE, norm)

        val lChars = charArrayOf('(', '（', '《', '“', '[')
        val rChars = charArrayOf(')', '）', '》', '”', ']')
        var totBr = 0
        var matchedBr = 0
        for (idx in lChars.indices) {
            val lc = countChar(norm, lChars[idx])
            val rc = countChar(norm, rChars[idx])
            totBr += lc + rc
            matchedBr += 2 * min(lc, rc)
        }
        val punctClosure = if (totBr > 0) matchedBr.toDouble() / totBr.toDouble() else 0.0

        val sLens = ArrayList<Int>(8)
        for (seg in SENT_SPLIT_RE.split(cleanNoEmote)) {
            val tr = trimUnicodeWhitespace(seg)
            if (tr.isNotEmpty()) {
                sLens += tr.codePointCount(0, tr.length)
            }
        }
        val nSents = max(1, sLens.size)
        if (sLens.isEmpty()) sLens += nCh
        val sMean = sLens.sum().toDouble() / sLens.size.toDouble()
        var sVarSum = 0.0
        for (x in sLens) {
            val d = x.toDouble() - sMean
            sVarSum += d * d
        }
        val sStd = sqrt(sVarSum / sLens.size.toDouble())
        val sentCv = min(2.0, sStd / (sMean + 1e-3))

        val commas = countChar(norm, ',') + countChar(norm, '，') + countChar(norm, '、')
        val periods = countChar(norm, '.') + countChar(norm, '。')
        val qExc = countChar(norm, '?') + countChar(norm, '？') + countChar(norm, '!') + countChar(norm, '！')
        val casualTone = countChar(norm, '~') + countChar(norm, '～') + countChar(norm, '…') +
            countChar(norm, '啦') + countChar(norm, '呢') + countChar(norm, '呀') +
            countChar(norm, '哇') + countChar(norm, '咯') + countChar(norm, '嘛') +
            countSubstring(norm, "哈哈") + countChar(norm, '草')

        val pPrice = countMatches(PROMO_PRICE_RE, clean)
        val pSku = countMatches(PROMO_MULTI_SKU_RE, clean)
        val pCta = countMatches(PROMO_CTA_RE, clean)
        val pShill = countMatches(PROMO_SHILL_RE, clean)
        val pKdb = if (PROMO_KEDAIBIAO_RE.matcher(clean).find()) 1.0f else 0.0f
        val pEnSelf = if (PROMO_EN_SELF_RE.matcher(clean).find()) 1.0f else 0.0f
        val hasOsUrl = if (OPENSOURCE_URL_RE.matcher(clean).find()) 1.0f else 0.0f
        val hasCommUrl = if (COMMERCE_URL_RE.matcher(clean).find()) 1.0f else 0.0f

        fun rate(cnt: Int): Float = min(1.5, ln(1.0 + cnt.toDouble() / per100) / 2.0).toFloat()

        return floatArrayOf(
            // 32-d base stylometry
            min(1.8, ln(1.0 + nCh.toDouble()) / 6.0).toFloat(),
            min(1.8, ln(1.0 + nB.toDouble()) / 6.5).toFloat(),
            min(1.0, entropy / 8.0).toFloat(),
            mattr64.toFloat(),
            (cjk.toDouble() / nCh.toDouble()).toFloat(),
            (asciiA.toDouble() / nCh.toDouble()).toFloat(),
            (digits.toDouble() / nCh.toDouble()).toFloat(),
            (kana.toDouble() / nCh.toDouble()).toFloat(),
            (hangul.toDouble() / nCh.toDouble()).toFloat(),
            min(1.0, (switches.toDouble() / nCh.toDouble()) * 6.0).toFloat(),
            min(1.0, cjkSpaces.toDouble() / max(1.0, nCh.toDouble() / 10.0)).toFloat(),
            rate(emdashes),
            rate(colons),
            punctClosure.toFloat(),
            rate(bookQuotes),
            rate(scorecards),
            rate(listMarks),
            hasOsUrl,
            min(1.0, ln(1.0 + emoteCnt.toDouble()) / 2.5).toFloat(),
            rate(kaomojis),
            meta.hasReplyHdr,
            min(1.5, ln(1.0 + nSents.toDouble()) / 3.5).toFloat(),
            min(1.5, ln(1.0 + sMean) / 5.0).toFloat(),
            min(1.5, ln(1.0 + sStd) / 4.5).toFloat(),
            min(1.0, commas.toDouble() / (commas + periods + 1).toDouble()).toFloat(),
            rate(qExc),
            rate(casualTone),
            rate(upperTech),
            meta.invisibleLog,
            meta.homoglyphRatio,
            meta.fullwidthRatio,
            meta.astralMathRatio,
            // 8-d spoof / quote / astral metadata
            meta.bidiFlag,
            meta.spoofAny,
            min(1.0f, meta.mentionCnt / 3.0f),
            if (quoteRatio > 0.02) 1.0f else 0.0f,
            quoteRatio.toFloat(),
            meta.astralEmojiLog,
            min(1.0, emoteCnt.toDouble() / max(1.0, nCh.toDouble() / 15.0)).toFloat(),
            if (QUOTE_INTRO_RE.matcher(clean).find()) 1.0f else 0.0f,
            // 8-d long-doc macro fingerprints
            min(1.5, ln(1.0 + nParas.toDouble()) / 2.5).toFloat(),
            min(1.5, paraLenCv).toFloat(),
            min(1.5, sentCv).toFloat(),
            min(1.0, mattrStd * 5.0).toFloat(),
            htDrift.toFloat(),
            rep4Ratio.toFloat(),
            rate(mdScaffolds),
            min(1.0, (if (nCh > 256) 1.0 else 0.0) * ln(1.0 + max(0, nCh - 256).toDouble()) / 7.0).toFloat(),
            // 8-d commercial / promo clues
            rate(pPrice),
            min(1.0, pSku.toDouble() / 3.0).toFloat(),
            rate(pCta),
            rate(pShill),
            pKdb,
            hasCommUrl,
            pEnSelf,
            max(0.0f, hasCommUrl - hasOsUrl)
        )
    }

    // -----------------------------------------------------------------------
    // 5. Token-Aligned 4-d Bounded-Stack Quote Scope FSM & Engram Bigram Hashes
    // -----------------------------------------------------------------------

    fun extractQuoteScope4d(cleanCps: IntArray, offsets: IntArray, nTok: Int): FloatArray {
        val out = FloatArray(nTok * QUOTE_SCOPE_DIM)
        val n = cleanCps.size
        if (nTok == 0 || n == 0) return out

        val states = ByteArray(n)
        val stackClose = IntArray(4)
        val stackOpenPos = IntArray(4)
        var sp = 0
        var unknownFlag = false
        var symDqOpen = false
        var symSqOpen = false

        for (i in 0 until n) {
            val cp = cleanCps[i]
            val openClose = when (cp) {
                '「'.code -> '」'.code
                '『'.code -> '』'.code
                '“'.code -> '”'.code
                '【'.code -> '】'.code
                '《'.code -> '》'.code
                else -> 0
            }
            if (openClose != 0) {
                states[i] = 3
                if (sp >= 4) {
                    unknownFlag = true
                } else {
                    stackClose[sp] = openClose
                    stackOpenPos[sp] = i
                    sp++
                }
            } else if (cp == '」'.code || cp == '』'.code || cp == '”'.code || cp == '】'.code || cp == '》'.code) {
                states[i] = 3
                if (sp > 0 && stackClose[sp - 1] == cp) {
                    sp--
                } else {
                    unknownFlag = true
                }
            } else if (cp == '"'.code || cp == '\''.code) {
                states[i] = 3
                val isOpen = if (cp == '"'.code) symDqOpen else symSqOpen
                if (!isOpen) {
                    if (sp >= 4) {
                        unknownFlag = true
                    } else {
                        if (cp == '"'.code) symDqOpen = true else symSqOpen = true
                        stackClose[sp] = cp
                        stackOpenPos[sp] = i
                        sp++
                    }
                } else if (sp > 0 && stackClose[sp - 1] == cp) {
                    sp--
                    if (cp == '"'.code) symDqOpen = false else symSqOpen = false
                } else {
                    unknownFlag = true
                }
            } else {
                states[i] = when {
                    unknownFlag -> 2
                    sp > 0 -> 1
                    else -> 0
                }
            }
        }

        if (sp > 0) {
            var firstUnclosed = stackOpenPos[0]
            for (k in 1 until sp) {
                if (stackOpenPos[k] < firstUnclosed) firstUnclosed = stackOpenPos[k]
            }
            for (i in (firstUnclosed + 1) until n) {
                if (states[i].toInt() != 3) {
                    states[i] = 2
                }
            }
        }

        for (ti in 0 until nTok) {
            val a = offsets[ti * 2].coerceIn(0, n)
            val b = offsets[ti * 2 + 1].coerceIn(a, n)
            val base = ti * 4
            if (b <= a) {
                out[base] = 1.0f
                continue
            }
            val invLen = 1.0f / (b - a).toFloat()
            for (ci in a until b) {
                val sid = states[ci].toInt()
                if (sid in 0..3) {
                    out[base + sid] += invLen
                }
            }
        }
        return out
    }

    fun makeEngramBigramIds(tokenIds: IntArray, buckets: Int): IntArray {
        val n = tokenIds.size
        val out = IntArray(n)
        val mod = (buckets - 1).toUInt()
        var prev = 0u
        for (i in 0 until n) {
            val tid = tokenIds[i].toUInt()
            val h = (prev * 1315423911u) xor (tid * 2654435761u)
            out[i] = ((h % mod) + 1u).toInt()
            prev = tid
        }
        return out
    }

    // -----------------------------------------------------------------------
    // 5b. MeguvizCAC v3.2.0 Arch-2 (`tok_side12 -> tok_side20`) & Arch-5 (`3-zone fovea`)
    // -----------------------------------------------------------------------

    /**
     * Deterministically expands `[B, L, 12]` -> `[B, L, 20]` with strict `P1 === 0.0` pad invariance,
     * aligned 1:1 with `meguviz_cac/v320_spec.py` (`augment_tok_side12_to_20`).
     */
    fun augmentTokSide12To20(
        ts12: FloatArray,
        attnMask: FloatArray,
        batchSize: Int,
        seqLen: Int,
        cleanTexts: List<String>? = null
    ): FloatArray {
        val out = FloatArray(batchSize * seqLen * TOK_SIDE_V320_DIM)
        if (batchSize <= 0 || seqLen <= 0) return out

        val ppl = FloatArray(seqLen)
        val validMask = BooleanArray(seqLen)

        for (i in 0 until batchSize) {
            val rowMaskOff = i * seqLen
            val rowInOff = rowMaskOff * TOK_SIDE_V25_DIM
            val rowOutOff = rowMaskOff * TOK_SIDE_V320_DIM

            var validLen = 0
            var pplSum64 = 0.0
            for (t in 0 until seqLen) {
                val isValid = attnMask[rowMaskOff + t] > 0.5f
                validMask[t] = isValid
                if (isValid) {
                    validLen++
                    val srcOff = rowInOff + t * TOK_SIDE_V25_DIM
                    val dstOff = rowOutOff + t * TOK_SIDE_V320_DIM
                    System.arraycopy(ts12, srcOff, out, dstOff, TOK_SIDE_V25_DIM)
                    val p0 = out[dstOff]
                    ppl[t] = p0
                    pplSum64 += p0.toDouble()
                } else {
                    ppl[t] = 0.0f
                }
            }

            val lastValid = max(0, validLen - 1)
            val mu = (pplSum64 / max(1.0, validLen.toDouble())).toFloat()

            for (t in 0 until seqLen) {
                if (!validMask[t]) continue
                val dstOff = rowOutOff + t * TOK_SIDE_V320_DIM

                // ch12: 1st-order surprisal velocity, 0 at t=0
                if (t >= 1) {
                    out[dstOff + 12] = (ppl[t] - ppl[t - 1]).coerceIn(-8.0f, 8.0f)
                }

                // ch13: 2nd-order surprisal acceleration, strictly inside [1, validLen - 1)
                if (t >= 1 && t < validLen - 1) {
                    out[dstOff + 13] = (ppl[t + 1] - 2.0f * ppl[t] + ppl[t - 1]).coerceIn(-10.0f, 10.0f)
                }

                // ch14 & ch15: 5-token local surprisal std & range (valid-prefix edge-replicated -> P1 === 0)
                if (validLen >= 2) {
                    val w0 = ppl[min(max(0, t - 2), lastValid)]
                    val w1 = ppl[min(max(0, t - 1), lastValid)]
                    val w2 = ppl[min(t, lastValid)]
                    val w3 = ppl[min(t + 1, lastValid)]
                    val w4 = ppl[min(t + 2, lastValid)]
                    val wMu = (w0 + w1 + w2 + w3 + w4) * 0.2f
                    val d0 = w0 - wMu
                    val d1 = w1 - wMu
                    val d2 = w2 - wMu
                    val d3 = w3 - wMu
                    val d4 = w4 - wMu
                    val wVar = (d0 * d0 + d1 * d1 + d2 * d2 + d3 * d3 + d4 * d4) * 0.2f
                    out[dstOff + 14] = sqrt(max(0.0f, wVar)).coerceIn(0.0f, 8.0f)
                    val wMax = max(max(max(w0, w1), max(w2, w3)), w4)
                    val wMin = min(min(min(w0, w1), min(w2, w3)), w4)
                    out[dstOff + 15] = (wMax - wMin).coerceIn(0.0f, 10.0f)
                }

                // ch16: DC-centered surprisal deviation (float64 sum guarantees exact P1 === 0)
                out[dstOff + 16] = (ppl[t] - mu).coerceIn(-8.0f, 8.0f)
            }

            // ch17..ch19: O(#spans) exact codepoint-space projection onto valid token bins
            if (cleanTexts != null && i < cleanTexts.size && validLen > 0) {
                val txt = cleanTexts[i]
                if (txt.isNotEmpty()) {
                    val nCh = txt.codePointCount(0, txt.length)
                    val u16ToCp = if (nCh == txt.length) null else buildUtf16ToCodePointMap(txt)

                    val enumSpans = findPatternCodePointSpans(V320_ENUM_MARKER_RE, txt, nCh, u16ToCp)
                    val nlSpans = findNewlineCodePointSpans(txt, nCh, u16ToCp)
                    val cmSpans = findPatternCodePointSpans(V320_CONTACT_MODEL_RE, txt, nCh, u16ToCp)

                    if (enumSpans.isNotEmpty() || nlSpans.isNotEmpty() || cmSpans.isNotEmpty()) {
                        if (validLen == 1 || nCh <= 1) {
                            if (enumSpans.isNotEmpty()) out[rowOutOff + 17] = 1.0f
                            if (nlSpans.isNotEmpty()) out[rowOutOff + 18] = 1.0f
                            if (cmSpans.isNotEmpty()) out[rowOutOff + 19] = 1.0f
                        } else {
                            val aArr = IntArray(validLen)
                            val bArr = IntArray(validLen)
                            val step = nCh.toDouble() / validLen.toDouble()
                            var prevEdge = 0
                            for (t in 0 until validLen) {
                                val nextEdge = if (t + 1 == validLen) nCh else ((t + 1).toDouble() * step).toInt()
                                aArr[t] = prevEdge
                                bArr[t] = max(prevEdge + 1, nextEdge)
                                prevEdge = nextEdge
                            }
                            projectSpansToChannel(out, rowOutOff, aArr, bArr, 17, enumSpans)
                            projectSpansToChannel(out, rowOutOff, aArr, bArr, 18, nlSpans)
                            projectSpansToChannel(out, rowOutOff, aArr, bArr, 19, cmSpans)
                        }
                    }
                }
            }
        }
        return out
    }

    /**
     * Character-level (Unicode codepoint exact) mirror of Arch-5 3-zone foveated windowing
     * (`[Head 224 | R0-Foveated Mid 160 | Tail 128]`), aligned 1:1 with `v320_spec.py`.
     */
    fun assembleFoveated3ZoneText(
        cleanText: String,
        maxChars: Int = 512,
        headC: Int = 224,
        midC: Int = 160,
        tailC: Int = 128,
        r0AiPeakRel: Double? = null,
        r0PrPeakRel: Double? = null,
        prSuspWeight: Double = 0.0
    ): String {
        val cps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(cleanText)
        val n = cps.size
        if (n <= maxChars) return cleanText
        val idxs = selectFoveated3ZoneIndices(
            seqLen = n,
            maxLen = maxChars,
            headLen = headC,
            midLen = midC,
            tailLen = tailC,
            r0AiPeakRel = r0AiPeakRel,
            r0PrPeakRel = r0PrPeakRel,
            prSuspWeight = prSuspWeight
        )
        val sb = StringBuilder(maxChars)
        for (idx in idxs) {
            sb.appendCodePoint(cps[idx])
        }
        return sb.toString()
    }

    internal fun selectFoveated3ZoneIndices(
        seqLen: Int,
        maxLen: Int = 512,
        headLen: Int = 224,
        midLen: Int = 160,
        tailLen: Int = 128,
        r0AiPeakRel: Double? = null,
        r0PrPeakRel: Double? = null,
        aiSuspWeight: Double = 1.0,
        prSuspWeight: Double = 0.0
    ): IntArray {
        require(headLen + midLen + tailLen == maxLen) { "3-zone sum must equal maxLen" }
        if (seqLen <= maxLen) return IntArray(seqLen) { it }

        val midLo = headLen
        val midHi = seqLen - tailLen
        val midAvail = midHi - midLo
        if (midAvail <= midLen) return IntArray(maxLen) { it }

        fun clampRel(v: Double?): Double? =
            if (v == null || !v.isFinite()) null else v.coerceIn(0.0, 1.0)

        fun windowAround(rel: Double, width: Int, lo: Int, hi: Int): Pair<Int, Int> {
            val center = (rel * seqLen.toDouble()).roundToInt()
            val s = max(lo, min(hi - width, center - width / 2))
            return s to (s + width)
        }

        val pAi = clampRel(r0AiPeakRel)
        val pPr = clampRel(r0PrPeakRel)
        val useDual = pAi != null &&
            pPr != null &&
            prSuspWeight > 0.25 &&
            abs(pAi - pPr) >= 0.18 &&
            midAvail >= midLen + 16

        val out = IntArray(maxLen)
        var outPos = 0
        for (k in 0 until headLen) out[outPos++] = k
        if (useDual) {
            val halfW = midLen / 2
            val (r1, r2) = if (pAi!! <= pPr!!) pAi to pPr else pPr to pAi
            val (s1, e1) = windowAround(r1, halfW, midLo, midHi - halfW)
            var (s2, e2) = windowAround(r2, halfW, max(e1, midLo), midHi)
            if (e2 - s2 < halfW) {
                s2 = max(e1, midHi - halfW)
                e2 = s2 + halfW
            }
            for (k in s1 until e1) out[outPos++] = k
            for (k in s2 until e2) out[outPos++] = k
        } else {
            val rel = when {
                pAi != null && pPr != null ->
                    (aiSuspWeight * pAi + prSuspWeight * pPr) / max(1e-6, aiSuspWeight + prSuspWeight)
                pAi != null -> pAi
                pPr != null -> pPr
                else -> 0.5
            }
            val (s, e) = windowAround(rel, midLen, midLo, midHi)
            for (k in s until e) out[outPos++] = k
        }
        for (k in midHi until seqLen) out[outPos++] = k
        return out
    }

    // -----------------------------------------------------------------------
    // 6. Meta-V2.2 / V2.4 / V2.5 Page-Level Cohort & Context Feature Extractor
    //    (`meta32` / `meta36` / `meta40`, `group_mask5`)
    // -----------------------------------------------------------------------

    fun extractMetaV22Batch(
        items: List<PluginCommentPageItem>,
        peerProbs: DoubleArray,
        useCohort: Boolean = true
    ): MetaV22Batch = extractMetaBatch(items, peerProbs, featDim = META_V22_DIM, useCohort = useCohort)

    fun extractMetaBatch(
        items: List<PluginCommentPageItem>,
        peerProbs: DoubleArray,
        featDim: Int = META_V22_DIM,
        useCohort: Boolean = true
    ): MetaV22Batch {
        val stride = when {
            featDim >= META_V25_DIM -> META_V25_DIM
            featDim >= META_V24_DIM -> META_V24_DIM
            else -> META_V22_DIM
        }
        val n = items.size
        val x = FloatArray(n * stride)
        val m = FloatArray(n * META_V22_GROUPS)
        val l = FloatArray(n)

        val vidIdx = LinkedHashMap<String, MutableList<Int>>()
        val tsArr = LongArray(n) { Long.MIN_VALUE }
        val minArr = IntArray(n) { -1 }
        val tris = Array<Set<String>>(n) { emptySet() }
        val bis = Array<Set<String>>(n) { emptySet() }

        for (i in 0 until n) {
            val item = items[i]
            val txt = item.text
            val txtLen = txt.codePointCount(0, txt.length)
            l[i] = txtLen.toFloat()
            tris[i] = metaNgrams(txt, 3)
            bis[i] = metaNgrams(txt, 2)

            val xOff = i * stride
            val mOff = i * META_V22_GROUPS

            // Group 0: clock (UTC+8 CST)
            val pts = item.postedEpochSec?.takeIf { it > 1_000_000_000L }
            if (pts != null) {
                tsArr[i] = pts
                val cstSec = Math.floorMod(pts + 8L * 3600L, 86400L).toInt()
                val hour = cstSec / 3600
                val minute = (cstSec % 3600) / 60
                minArr[i] = minute
                m[mOff + 0] = 1.0f
                x[xOff + 0] = if (minute == 1 || minute == 2) 1.0f else 0.0f
                x[xOff + 1] = if (minute in 0..4) 1.0f else 0.0f
                x[xOff + 2] = if (minute in 30..34) 1.0f else 0.0f
                x[xOff + 3] = if ((minute % 15) <= 4) 1.0f else 0.0f
                x[xOff + 4] = if (hour in 0..5) 1.0f else 0.0f
            }

            // Group 1: struct & Group 2: reply
            val isTop = item.isTop
            if (isTop != null) {
                m[mOff + 1] = 1.0f
                x[xOff + 5] = if (isTop) 1.0f else 0.0f
                x[xOff + 6] = 1.0f - x[xOff + 5]
                val repCnt = item.replyCount
                if (repCnt != null) {
                    m[mOff + 2] = 1.0f
                    if (isTop) {
                        x[xOff + 7] = if (repCnt == 0) 1.0f else 0.0f
                        x[xOff + 8] = if (repCnt == 0) 0.0f else 1.0f
                    }
                }
            }

            // Group 3: title
            val vt = trimUnicodeWhitespace(item.videoTitle.orEmpty())
            if (vt.isNotEmpty()) {
                m[mOff + 3] = 1.0f
                val lcs = longestCommonSubstringLen(txt, vt).toDouble()
                val vtLen = vt.codePointCount(0, vt.length)
                x[xOff + 9] = if (lcs >= 4.0) 1.0f else 0.0f
                x[xOff + 10] = min(1.0, lcs / max(1.0, min(txtLen, vtLen).toDouble())).toFloat()
                val bVt = metaNgrams(vt, 2)
                if (bis[i].isNotEmpty() && bVt.isNotEmpty()) {
                    val inter = countSetIntersection(bis[i], bVt)
                    x[xOff + 11] = (inter.toDouble() / max(1, min(bis[i].size, bVt.size)).toDouble()).toFloat()
                }
            }

            // Cross-video dup (any_valid gated)
            x[xOff + 12] = if (item.crossVideoExactDupCount >= 2 && txtLen >= 12) 1.0f else 0.0f

            val vid = trimUnicodeWhitespace(item.videoId.orEmpty())
            if (vid.isNotEmpty()) {
                vidIdx.getOrPut(vid) { ArrayList() }.add(i)
            }
        }

        // Group 4: strictly Leave-One-Out within-video cohort cascade & temporal-burst
        if (useCohort) {
            val cvecs = if (stride >= META_V24_DIM && n >= 2) {
                Array(n) { i -> cadenceVec8V24(items[i].text) }
            } else {
                null
            }

            for ((_, idxs) in vidIdx) {
                val nv = idxs.size
                if (nv < 2) continue
                val ordPos = (0 until nv).sortedBy { k ->
                    val ts = tsArr[idxs[k]]
                    if (ts == Long.MIN_VALUE) 0L else ts
                }
                val idxsS = IntArray(nv) { idxs[ordPos[it]] }
                val pv = DoubleArray(nv) { peerProbs[idxsS[it]] }
                val pHard = DoubleArray(nv) { max(0.0, pv[it] - 0.30) / 0.70 }
                val isTopV = BooleanArray(nv) { x[idxsS[it] * stride + 5] > 0.5f }
                val topPositions = ArrayList<Int>(nv)
                val topPosMap = HashMap<Int, Int>(nv)
                for (pos in 0 until nv) {
                    if (isTopV[pos]) {
                        topPosMap[pos] = topPositions.size
                        topPositions += pos
                    }
                }
                var pSum = 0.0
                var phSum = 0.0
                for (k in 0 until nv) {
                    pSum += pv[k]
                    phSum += pHard[k]
                }

                for (a in 0 until nv) {
                    val i = idxsS[a]
                    val xOff = i * stride
                    m[i * META_V22_GROUPS + 4] = 1.0f
                    val np = (nv - 1).toDouble()
                    val eb = (pSum - pv[a] + 8.0 * 0.05) / (np + 8.0)
                    val ebExc = eb - 0.05
                    x[xOff + 13] = ebExc.toFloat()
                    x[xOff + 14] = (max(0.0, ebExc) * x[xOff + 5].toDouble()).toFloat()
                    x[xOff + 15] = (ln(1.0 + max(0.0, phSum - pHard[a])) / 3.0).toFloat()

                    val ti = tsArr[i]
                    if (ti != Long.MIN_VALUE) {
                        var hasPeerTs = false
                        var dotPhK5 = 0.0
                        var sumPh60 = 0.0
                        var dotPK5 = 0.0
                        var sumK5 = 0.0
                        var dotPK30 = 0.0
                        var sumK30 = 0.0
                        var dotPK2h = 0.0
                        var sumK2h = 0.0
                        for (b in 0 until nv) {
                            if (b == a) continue
                            val tb = tsArr[idxsS[b]]
                            if (tb == Long.MIN_VALUE) continue
                            hasPeerTs = true
                            val dt = abs((tb - ti).toDouble())
                            val k5 = exp(-dt / 300.0)
                            val k30 = exp(-dt / 1800.0)
                            val k2h = exp(-dt / 7200.0)
                            dotPhK5 += pHard[b] * k5
                            if (dt <= 60.0) sumPh60 += pHard[b]
                            dotPK5 += pv[b] * k5
                            sumK5 += k5
                            dotPK30 += pv[b] * k30
                            sumK30 += k30
                            dotPK2h += pv[b] * k2h
                            sumK2h += k2h
                        }
                        if (hasPeerTs) {
                            x[xOff + 16] = tanh(dotPhK5).toFloat()
                            x[xOff + 17] = tanh(sumPh60).toFloat()
                            x[xOff + 18] = ((dotPK5 + 1.5 * eb) / (sumK5 + 1.5) - eb).toFloat()
                            x[xOff + 19] = ((dotPK30 + 1.5 * eb) / (sumK30 + 1.5) - eb).toFloat()
                            x[xOff + 20] = ((dotPK2h + 1.5 * eb) / (sumK2h + 1.5) - eb).toFloat()
                        }

                        var nb4Cnt = 0
                        var nb4PSum = 0.0
                        var nb4Dot = 0.0
                        var nb4WSum = 0.0
                        for (b in intArrayOf(a - 2, a - 1, a + 1, a + 2)) {
                            if (b in 0 until nv && tsArr[idxsS[b]] != Long.MIN_VALUE) {
                                nb4Cnt++
                                nb4PSum += pv[b]
                                val dt = abs((tsArr[idxsS[b]] - ti).toDouble())
                                val w = 1.0 / (1.0 + dt / 3600.0)
                                nb4Dot += pv[b] * w
                                nb4WSum += w
                            }
                        }
                        if (nb4Cnt > 0) {
                            val r4 = nb4PSum / nb4Cnt.toDouble()
                            x[xOff + 21] = r4.toFloat()
                            x[xOff + 22] = (nb4Dot / (nb4WSum + 0.5)).toFloat()
                            x[xOff + 24] = (r4 - eb).toFloat()
                        }

                        val trK = topPosMap[a]
                        if (trK != null && topPositions.size >= 2) {
                            var tnbCnt = 0
                            var tnbDot = 0.0
                            var tnbWSum = 0.0
                            for (rk in intArrayOf(trK - 2, trK - 1, trK + 1, trK + 2)) {
                                if (rk in 0 until topPositions.size) {
                                    val pos = topPositions[rk]
                                    val tb = tsArr[idxsS[pos]]
                                    if (tb != Long.MIN_VALUE) {
                                        tnbCnt++
                                        val dt = abs((tb - ti).toDouble())
                                        val w = 1.0 / (1.0 + dt / 3600.0)
                                        tnbDot += pv[pos] * w
                                        tnbWSum += w
                                    }
                                }
                            }
                            if (tnbCnt > 0) {
                                x[xOff + 23] = (tnbDot / (tnbWSum + 0.5)).toFloat()
                            }
                        }

                        var nb2Max = Double.NEGATIVE_INFINITY
                        for (b in intArrayOf(a - 1, a + 1)) {
                            if (b in 0 until nv && tsArr[idxsS[b]] != Long.MIN_VALUE) {
                                val dt = abs((tsArr[idxsS[b]] - ti).toDouble())
                                val w = 1.0 / (1.0 + dt / 3600.0)
                                val v = pHard[b] * w
                                if (v > nb2Max) nb2Max = v
                            }
                        }
                        if (nb2Max > Double.NEGATIVE_INFINITY) {
                            x[xOff + 25] = nb2Max.toFloat()
                        }
                    }

                    val mi = minArr[i]
                    if (mi >= 0) {
                        var sumSync = 0.0
                        var anyHit = false
                        for (b in 0 until nv) {
                            if (b == a) continue
                            val mb = minArr[idxsS[b]]
                            if (mb < 0) continue
                            val dRaw = abs(mb - mi).toDouble()
                            val md = min(dRaw, 60.0 - dRaw)
                            if (md <= 2.0) {
                                sumSync += pHard[b]
                                anyHit = true
                            }
                        }
                        if (anyHit) {
                            x[xOff + 26] = tanh(sumSync).toFloat()
                        }
                    }

                    val tiSet = tris[i]
                    val biSet = bis[i]
                    var b3 = 0.0
                    var b2h = 0.0
                    for (b in 0 until nv) {
                        if (b == a) continue
                        val j = idxsS[b]
                        val pjv = pv[b]
                        val phv = pHard[b]
                        if (pjv < 0.08) continue
                        if (tiSet.isNotEmpty() && tris[j].isNotEmpty()) {
                            val it = countSetIntersection(tiSet, tris[j])
                            if (it >= 2) {
                                val union = tiSet.size + tris[j].size - it
                                val v = (it.toDouble() / union.toDouble()) * pjv
                                if (v > b3) b3 = v
                            }
                        }
                        if (phv > 0.0 && biSet.isNotEmpty() && bis[j].isNotEmpty()) {
                            val it = countSetIntersection(biSet, bis[j])
                            if (it >= 2 || (biSet.size <= 6 && it >= 1)) {
                                val union = biSet.size + bis[j].size - it
                                val v = (it.toDouble() / union.toDouble()) * phv
                                if (v > b2h) b2h = v
                            }
                        }
                    }
                    x[xOff + 27] = b3.toFloat()
                    x[xOff + 28] = b2h.toFloat()

                    // Converging Domain-Monotonic Synergies
                    val cePos = max(0.0, x[xOff + 24].toDouble())
                    x[xOff + 29] = (cePos * x[xOff + 5].toDouble()).toFloat()
                    x[xOff + 30] = (cePos * max(x[xOff + 1].toDouble(), x[xOff + 26].toDouble())).toFloat()
                    x[xOff + 31] = (x[xOff + 21].toDouble() * x[xOff + 28].toDouble()).toFloat()
                }

                // Meta-V2.4 cols 32..35: Zero-PII LOO Section-Timeline Cadence (requires nv >= 4)
                if (stride >= META_V24_DIM && nv >= 4 && cvecs != null) {
                    val lv = DoubleArray(nv) { l[idxsS[it]].toDouble() }
                    val globIqr = max(8.0, numpyPercentile(lv, 75.0) - numpyPercentile(lv, 25.0))
                    for (a in 0 until nv) {
                        val i = idxsS[a]
                        val xOff = i * stride
                        val nb8Lo = max(0, a - 4)
                        val nb8Hi = min(nv, a + 5)
                        val nb8Count = (nb8Hi - nb8Lo) - 1
                        if (nb8Count >= 3) {
                            val locL = DoubleArray(nb8Count)
                            var locPSum = 0.0
                            var k = 0
                            for (b in nb8Lo until nb8Hi) {
                                if (b == a) continue
                                locL[k++] = lv[b]
                                locPSum += pv[b]
                            }
                            val locIqr = numpyPercentile(locL, 75.0) - numpyPercentile(locL, 25.0)
                            val locMed = numpyMedian(locL)
                            val iqrShrink = max(0.0, 1.0 - locIqr / globIqr)
                            val lenMatch = exp(-abs(lv[a] - locMed) / max(12.0, locIqr + 4.0))
                            x[xOff + 32] = (iqrShrink * lenMatch * (locPSum / nb8Count.toDouble())).toFloat()

                            val nb6Lo = max(0, a - 3)
                            val nb6Hi = min(nv, a + 4)
                            val ti = tsArr[i]
                            val cva = cvecs[i]
                            var cadDot = 0.0
                            var w6Sum = 0.0
                            for (b in nb6Lo until nb6Hi) {
                                if (b == a) continue
                                val j = idxsS[b]
                                val cosVal = dotFloat8(cvecs[j], cva).coerceIn(0.0, 1.0)
                                val w = if (ti != Long.MIN_VALUE) {
                                    val tb = tsArr[j]
                                    val dt = if (tb == Long.MIN_VALUE) 7200.0 else abs((tb - ti).toDouble())
                                    1.0 / (1.0 + dt / 3600.0)
                                } else {
                                    1.0
                                }
                                val cadSim = max(0.0, cosVal - 0.72) / 0.28
                                cadDot += cadSim * pv[b] * w
                                w6Sum += w
                            }
                            x[xOff + 33] = (cadDot / (w6Sum + 0.5)).toFloat()

                            val leftLo = max(0, a - 4)
                            var ml = 0.0
                            if (a > leftLo) {
                                var s = 0.0
                                for (b in leftLo until a) s += pv[b]
                                ml = s / (a - leftLo).toDouble()
                            }
                            val rightHi = min(nv, a + 5)
                            var mr = 0.0
                            if (rightHi > a + 1) {
                                var s = 0.0
                                for (b in (a + 1) until rightHi) s += pv[b]
                                mr = s / (rightHi - (a + 1)).toDouble()
                            }
                            x[xOff + 34] = (abs(mr - ml) * max(ml, mr)).toFloat()
                            x[xOff + 35] = (x[xOff + 33].toDouble() * max(x[xOff + 16].toDouble(), x[xOff + 21].toDouble())).toFloat()
                        }
                    }
                }

                // Meta-V2.5 cols 36..39: Zero-PII Zero-Retention LOO Cohort Features (strictly zero-anchored on clean videos)
                if (stride >= META_V25_DIM && cvecs != null) {
                    val pvClip = DoubleArray(nv) { peerProbs[idxs[it]].coerceIn(1e-4, 1.0 - 1e-4) }
                    val zv = DoubleArray(nv) { k -> ln(pvClip[k] / (1.0 - pvClip[k])) }
                    val phClip = DoubleArray(nv) { k -> max(0.0, pvClip[k] - 0.30) / 0.70 }
                    var phClipSum = 0.0
                    for (v in phClip) phClipSum += v
                    val bk = IntArray(nv) { k -> metaLenBucketV25(l[idxs[k]].toDouble()) }

                    for (a in 0 until nv) {
                        val i = idxs[a]
                        if (m[i * META_V22_GROUPS + 4] <= 0.5f) continue
                        val otherPhSum = max(0.0, phClipSum - phClip[a])
                        if (otherPhSum <= 1e-6) continue

                        val xOff = i * stride

                        // col 36: z_page_rel_mad — LOO residual vs bottom-60% clean background median/MAD
                        val zOth = DoubleArray(nv - 1)
                        var oz = 0
                        for (b in 0 until nv) {
                            if (b != a) zOth[oz++] = zv[b]
                        }
                        zOth.sort()
                        val nBg = max(1, ceil(0.60 * zOth.size.toDouble()).toInt())
                        val zBg = zOth.copyOfRange(0, nBg)
                        val bgMed = numpyMedian(zBg)
                        val absDev = DoubleArray(nBg) { k -> abs(zBg[k] - bgMed) }
                        val bgMad = max(0.35, numpyMedian(absDev) * 1.4826)
                        val relZ = max(0.0, (zv[a] - bgMed) / bgMad - 0.5)
                        val raidGate = tanh(otherPhSum / 2.0)
                        x[xOff + 36] = (tanh(relZ / 3.0) * raidGate).toFloat()

                        // col 37: peer_template_sim_max — LOO max char 3-gram Jaccard vs high-risk (p_hard > 0) peers
                        val tiSet = tris[i]
                        var bestTpl = 0.0
                        if (tiSet.isNotEmpty()) {
                            for (b in 0 until nv) {
                                if (b == a || phClip[b] <= 0.0) continue
                                val tjSet = tris[idxs[b]]
                                if (tjSet.isEmpty()) continue
                                val inter = countSetIntersection(tiSet, tjSet)
                                if (inter >= 2) {
                                    val union = tiSet.size + tjSet.size - inter
                                    val sc = (inter.toDouble() / union.toDouble()) * phClip[b]
                                    if (sc > bestTpl) bestTpl = sc
                                }
                            }
                        }
                        x[xOff + 37] = bestTpl.toFloat()

                        // col 38: burst_local_density — LOO +-30min high-risk peer cluster density
                        val tiTs = tsArr[i]
                        if (tiTs != Long.MIN_VALUE) {
                            var ph30 = 0.0
                            var cnt30 = 0
                            for (b in 0 until nv) {
                                if (b == a) continue
                                val tb = tsArr[idxs[b]]
                                if (tb == Long.MIN_VALUE) continue
                                if (abs((tb - tiTs).toDouble()) <= 1800.0) {
                                    ph30 += phClip[b]
                                    cnt30++
                                }
                            }
                            if (cnt30 > 0) {
                                x[xOff + 38] = (tanh(ph30 / 2.0) * (ph30 / (cnt30.toDouble() + 2.0))).toFloat()
                            }
                        }

                        // col 39: len_norm_cadence_dev — LOO same-length-bucket AI-peer vs clean-peer cadence alignment
                        val bka = bk[a]
                        val cva = cvecs[i]
                        var wAiSum = 0.0
                        var cosAiDot = 0.0
                        var cosClSum = 0.0
                        var cosClCnt = 0
                        for (b in 0 until nv) {
                            if (b == a || bk[b] != bka) continue
                            val isAiPeer = phClip[b] > 0.0
                            val isClPeer = pvClip[b] <= 0.25
                            if (!isAiPeer && !isClPeer) continue
                            val cosVal = dotFloat8(cvecs[idxs[b]], cva).coerceIn(0.0, 1.0)
                            if (isAiPeer) {
                                cosAiDot += cosVal * phClip[b]
                                wAiSum += phClip[b]
                            }
                            if (isClPeer) {
                                cosClSum += cosVal
                                cosClCnt++
                            }
                        }
                        if (wAiSum > 0.0) {
                            val cosAi = cosAiDot / max(1e-6, wAiSum)
                            val cosCl = if (cosClCnt > 0) cosClSum / cosClCnt.toDouble() else 0.70
                            x[xOff + 39] = (max(0.0, cosAi - cosCl) * tanh(wAiSum / 1.5)).toFloat()
                        }
                    }
                }
            }
        }

        return MetaV22Batch(x, m, l, stride)
    }

    // -----------------------------------------------------------------------
    // Internal Helpers
    // -----------------------------------------------------------------------

    private const val LN_2 = 0.6931471805599453

    private fun defaultPh16(): FloatArray = FloatArray(M6_PH_DIM).apply {
        this[3] = 1.0f
        this[14] = 1.0f
    }

    private fun sanitizeFinite(v: Float, lo: Float, hi: Float): Float = when {
        v.isNaN() -> 0.0f
        v == Float.POSITIVE_INFINITY -> hi
        v == Float.NEGATIVE_INFINITY -> lo
        else -> v
    }

    private fun translateT2S(s: String): String {
        val len = s.length
        var firstChanged = -1
        for (i in 0 until len) {
            if (T2S_BMP[s[i].code] != '\u0000') {
                firstChanged = i
                break
            }
        }
        if (firstChanged < 0) return s
        val out = s.toCharArray()
        for (i in firstChanged until len) {
            val mapped = T2S_BMP[out[i].code]
            if (mapped != '\u0000') out[i] = mapped
        }
        return String(out)
    }

    private fun isZeroWidth(cp: Int): Boolean = when (cp) {
        0x200B, 0x200C, 0x200D, 0x200E, 0x200F, 0x2060, 0xFEFF, 0x00AD, 0x034F, 0x061C -> true
        else -> (cp in 0xE0000..0xE007F) || (cp in 0xFE00..0xFE0F) || (cp in 0xE0100..0xE01EF)
    }

    private fun isBidiOverride(cp: Int): Boolean =
        (cp in 0x202A..0x202E) || (cp in 0x2066..0x2069)

    private fun foldMathAlphanum(cp: Int): Int {
        if (cp !in 0x1D400..0x1D7FF) return 0
        if (cp in 0x1D7CE..0x1D7FF) return '0'.code + ((cp - 0x1D7CE) % 10)
        if (cp <= 0x1D6A3) {
            val off = (cp - 0x1D400) % 52
            return if (off < 26) 'A'.code + off else 'a'.code + (off - 26)
        }
        return 0
    }

    private fun confusableLatin(cp: Int): Int = when (cp) {
        'а'.code -> 'a'.code; 'е'.code -> 'e'.code; 'о'.code -> 'o'.code; 'р'.code -> 'p'.code
        'с'.code -> 'c'.code; 'у'.code -> 'y'.code; 'х'.code -> 'x'.code; 'і'.code -> 'i'.code
        'ј'.code -> 'j'.code; 'ѕ'.code -> 's'.code; 'ԁ'.code -> 'd'.code
        'А'.code -> 'A'.code; 'В'.code -> 'B'.code; 'Е'.code -> 'E'.code; 'К'.code -> 'K'.code
        'М'.code -> 'M'.code; 'Н'.code -> 'H'.code; 'О'.code -> 'O'.code; 'Р'.code -> 'P'.code
        'С'.code -> 'C'.code; 'Т'.code -> 'T'.code; 'Х'.code -> 'X'.code; 'І'.code -> 'I'.code
        'Ј'.code -> 'J'.code; 'Ѕ'.code -> 'S'.code
        'α'.code -> 'a'.code; 'ο'.code -> 'o'.code; 'ρ'.code -> 'p'.code; 'ν'.code -> 'v'.code
        'κ'.code -> 'k'.code; 'χ'.code -> 'x'.code; 'ι'.code -> 'i'.code; 'ε'.code -> 'e'.code
        'Α'.code -> 'A'.code; 'Β'.code -> 'B'.code; 'Ε'.code -> 'E'.code; 'Ζ'.code -> 'Z'.code
        'Η'.code -> 'H'.code; 'Ι'.code -> 'I'.code; 'Κ'.code -> 'K'.code; 'Μ'.code -> 'M'.code
        'Ν'.code -> 'N'.code; 'Ο'.code -> 'O'.code; 'Ρ'.code -> 'P'.code; 'Τ'.code -> 'T'.code
        'Υ'.code -> 'Y'.code; 'Χ'.code -> 'X'.code
        else -> 0
    }

    private fun styleScriptBucket(cp: Int): Int = when {
        (cp in 0x4E00..0x9FFF) || (cp in 0x3400..0x4DBF) || (cp in 0xF900..0xFAFF) -> 1
        (cp in 65..90) || (cp in 97..122) -> 2
        cp in 48..57 -> 3
        cp in 0x3040..0x30FF -> 4
        cp in 0xAC00..0xD7AF -> 5
        else -> 0
    }

    private fun computeMattr64(compact: IntArray): Pair<Double, Double> {
        val n = compact.size
        if (n == 0) return 0.0 to 0.0
        val window = 64
        val stride = 32
        val seen = HashSet<Int>(96)
        if (n <= window) {
            for (c in compact) seen.add(c)
            return (seen.size.toDouble() / n.toDouble()) to 0.0
        }
        val vals = ArrayList<Double>((n - window) / stride + 1)
        var st = 0
        while (st + window <= n) {
            seen.clear()
            for (k in st until st + window) seen.add(compact[k])
            vals += seen.size.toDouble() / window.toDouble()
            st += stride
        }
        if (vals.isEmpty()) {
            seen.clear()
            for (c in compact) seen.add(c)
            return (seen.size.toDouble() / n.toDouble()) to 0.0
        }
        var sum = 0.0
        for (v in vals) sum += v
        val mean = sum / vals.size.toDouble()
        var varSum = 0.0
        for (v in vals) {
            val d = v - mean
            varSum += d * d
        }
        return mean to sqrt(varSum / vals.size.toDouble())
    }

    private fun computeRepeat4GramRatio(compact: IntArray): Double {
        val n = compact.size
        if (n < 12) return 0.0
        val total = n - 3
        val seen = HashSet<Long>(min(total * 2, 1024))
        var rep = 0
        for (i in 0 until total) {
            // 4 code points -> pack into 64-bit hash key with exact fallback collisions eliminated via String only if astral
            val c0 = compact[i]
            val c1 = compact[i + 1]
            val c2 = compact[i + 2]
            val c3 = compact[i + 3]
            if ((c0 or c1 or c2 or c3) <= 0xFFFF) {
                val key = (c0.toLong() shl 48) or
                    ((c1.toLong() and 0xFFFFL) shl 32) or
                    ((c2.toLong() and 0xFFFFL) shl 16) or
                    (c3.toLong() and 0xFFFFL)
                if (!seen.add(key)) rep++
            } else {
                // Rare astral 4-gram path: exact fallback
                return computeRepeat4GramRatioExact(compact)
            }
        }
        return min(1.0, (rep.toDouble() / max(1, total).toDouble()) * 2.5)
    }

    private fun computeRepeat4GramRatioExact(compact: IntArray): Double {
        val total = compact.size - 3
        val seen = HashSet<List<Int>>(total * 2)
        var rep = 0
        for (i in 0 until total) {
            val gram = listOf(compact[i], compact[i + 1], compact[i + 2], compact[i + 3])
            if (!seen.add(gram)) rep++
        }
        return min(1.0, (rep.toDouble() / max(1, total).toDouble()) * 2.5)
    }

    private fun computeHeadTailLexDrift(compact: IntArray): Double {
        val n = compact.size
        if (n < 80) return 0.0
        val k = max(24, (n.toDouble() * 0.35).toInt())
        val bgH = HashSet<Long>(k * 2)
        val bgT = HashSet<Long>(k * 2)
        for (i in 0 until k - 1) {
            bgH.add((compact[i].toLong() shl 24) or (compact[i + 1].toLong() and 0xFFFFFFL))
        }
        val tStart = n - k
        for (i in tStart until n - 1) {
            bgT.add((compact[i].toLong() shl 24) or (compact[i + 1].toLong() and 0xFFFFFFL))
        }
        if (bgH.isEmpty() || bgT.isEmpty()) return 0.0
        var inter = 0
        for (g in bgH) {
            if (g in bgT) inter++
        }
        val union = bgH.size + bgT.size - inter
        return 1.0 - (inter.toDouble() / union.toDouble())
    }

    private fun metaNgrams(s: String, n: Int): Set<String> {
        val clean = META_PUNCT_STRIP_RE.matcher(s).replaceAll("")
        val cps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(clean)
        if (cps.size < n) return emptySet()
        val set = HashSet<String>(cps.size * 2)
        val sb = StringBuilder(n * 2)
        for (i in 0..(cps.size - n)) {
            sb.setLength(0)
            for (k in 0 until n) sb.appendCodePoint(cps[i + k])
            set.add(sb.toString())
        }
        return set
    }

    private fun longestCommonSubstringLen(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        val aCps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(takeCodePoints(a, 160))
        val bCps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(takeCodePoints(b, 100))
        val lb = bCps.size
        var prev = IntArray(lb + 1)
        var best = 0
        for (ca in aCps) {
            val curr = IntArray(lb + 1)
            for (j in 1..lb) {
                if (ca == bCps[j - 1]) {
                    val v = prev[j - 1] + 1
                    curr[j] = v
                    if (v > best) best = v
                }
            }
            prev = curr
        }
        return best
    }

    private fun countSetIntersection(a: Set<String>, b: Set<String>): Int {
        val (small, large) = if (a.size <= b.size) a to b else b to a
        var cnt = 0
        for (item in small) {
            if (item in large) cnt++
        }
        return cnt
    }

    private fun countMatches(p: Pattern, s: String): Int {
        val m = p.matcher(s)
        var c = 0
        while (m.find()) c++
        return c
    }

    private fun countChar(s: String, ch: Char): Int {
        var c = 0
        for (i in 0 until s.length) {
            if (s[i] == ch) c++
        }
        return c
    }

    private fun countSubstring(s: String, sub: String): Int {
        var c = 0
        var idx = 0
        while (true) {
            val found = s.indexOf(sub, idx)
            if (found < 0) break
            c++
            idx = found + sub.length
        }
        return c
    }

    private fun takeCodePoints(s: String, limit: Int): String {
        if (limit <= 0) return ""
        var count = 0
        var i = 0
        while (i < s.length && count < limit) {
            i += Character.charCount(s.codePointAt(i))
            count++
        }
        return if (i >= s.length) s else s.substring(0, i)
    }

    internal fun trimUnicodeWhitespace(s: String): String {
        var start = 0
        var end = s.length
        while (start < end) {
            val cp = s.codePointAt(start)
            if (!isPythonWhitespace(cp)) break
            start += Character.charCount(cp)
        }
        while (end > start) {
            val cp = s.codePointBefore(end)
            if (!isPythonWhitespace(cp)) break
            end -= Character.charCount(cp)
        }
        return if (start == 0 && end == s.length) s else s.substring(start, end)
    }

    private fun collapseUnicodeWhitespace(s: String): String {
        val sb = StringBuilder(s.length)
        var inWs = true
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            if (isPythonWhitespace(cp)) {
                if (!inWs) {
                    sb.append(' ')
                    inWs = true
                }
            } else {
                sb.appendCodePoint(cp)
                inWs = false
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    internal fun isPythonWhitespace(cp: Int): Boolean {
        if (cp <= 0x20) {
            return cp == 0x20 || cp == 0x09 || cp == 0x0A || cp == 0x0B || cp == 0x0C || cp == 0x0D ||
                cp == 0x1C || cp == 0x1D || cp == 0x1E || cp == 0x1F
        }
        if (cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp == 0x2028 || cp == 0x2029 || cp == 0x202F ||
            cp == 0x205F || cp == 0x3000 || (cp in 0x2000..0x200A)
        ) {
            return true
        }
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp)
    }

    private fun buildUtf16ToCodePointMap(s: String): IntArray {
        val map = IntArray(s.length + 1)
        var cpIdx = 0
        var i = 0
        while (i < s.length) {
            map[i] = cpIdx
            val cc = Character.charCount(s.codePointAt(i))
            if (cc == 2 && i + 1 < s.length) {
                map[i + 1] = cpIdx
            }
            i += cc
            cpIdx++
        }
        map[s.length] = cpIdx
        return map
    }

    private fun findPatternCodePointSpans(
        pattern: Pattern,
        txt: String,
        nCh: Int,
        u16ToCp: IntArray?
    ): IntArray {
        val matcher = pattern.matcher(txt)
        var buf: IntArray? = null
        var count = 0
        while (matcher.find()) {
            val s = if (u16ToCp == null) matcher.start() else u16ToCp[matcher.start()]
            val e = min(nCh, if (u16ToCp == null) matcher.end() else u16ToCp[matcher.end()])
            if (e <= s) continue
            if (buf == null) buf = IntArray(8)
            if (count + 2 > buf.size) buf = buf.copyOf(buf.size * 2)
            buf[count++] = s
            buf[count++] = e
        }
        return if (buf == null) IntArray(0) else buf.copyOf(count)
    }

    private fun findNewlineCodePointSpans(txt: String, nCh: Int, u16ToCp: IntArray?): IntArray {
        var idx = txt.indexOf('\n')
        if (idx < 0) return IntArray(0)
        var buf = IntArray(8)
        var count = 0
        while (idx >= 0) {
            val cpPos = if (u16ToCp == null) idx else u16ToCp[idx]
            val s = max(0, cpPos - 1)
            val e = min(nCh, cpPos + 2)
            if (count + 2 > buf.size) buf = buf.copyOf(buf.size * 2)
            buf[count++] = s
            buf[count++] = e
            idx = txt.indexOf('\n', idx + 1)
        }
        return buf.copyOf(count)
    }

    private fun projectSpansToChannel(
        out: FloatArray,
        rowOutOff: Int,
        aArr: IntArray,
        bArr: IntArray,
        chIdx: Int,
        spans: IntArray
    ) {
        var p = 0
        while (p < spans.size) {
            val s = spans[p]
            val e = spans[p + 1]
            p += 2
            if (e <= s) continue
            val tLo = upperBound(bArr, s)
            val tHi = lowerBound(aArr, e)
            for (t in tLo until tHi) {
                out[rowOutOff + t * TOK_SIDE_V320_DIM + chIdx] = 1.0f
            }
        }
    }

    private fun upperBound(arr: IntArray, target: Int): Int {
        var lo = 0
        var hi = arr.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (arr[mid] <= target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun lowerBound(arr: IntArray, target: Int): Int {
        var lo = 0
        var hi = arr.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (arr[mid] < target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun cadenceVec8V24(text: String): FloatArray {
        val s = trimUnicodeWhitespace(text)
        val cps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(s)
        val n = max(1, cps.size)
        val rawParts = META_V24_CLAUSE_SPLIT_RE.split(s)
        val partLens = ArrayList<Double>(rawParts.size.coerceAtLeast(1))
        for (p in rawParts) {
            if (trimUnicodeWhitespace(p).isNotEmpty()) {
                partLens += p.codePointCount(0, p.length).toDouble()
            }
        }
        if (partLens.isEmpty()) partLens += n.toDouble()
        val pa = DoubleArray(partLens.size) { partLens[it] }
        val nCl = pa.size
        var muSum = 0.0
        for (v in pa) muSum += v
        val muCl = muSum / nCl.toDouble()
        val iqrCl = if (nCl >= 2) numpyPercentile(pa, 75.0) - numpyPercentile(pa, 25.0) else 0.0

        var nComma = 0
        var nPer = 0
        var nSp = 0
        var nEx = 0
        for (cp in cps) {
            when (cp) {
                '，'.code, ','.code -> nComma++
                '。'.code, '.'.code, '！'.code, '!'.code, '？'.code, '?'.code -> nPer++
                ' '.code -> nSp++
            }
            if (cp > 0x1F000 || cp == '！'.code || cp == '？'.code || cp == '!'.code || cp == '?'.code || cp == '~'.code || cp == '～'.code) {
                nEx++
            }
        }
        val nD = n.toDouble()
        val v = doubleArrayOf(
            ln(1.0 + nD) / 5.0,
            ln(1.0 + nCl.toDouble()) / 3.0,
            min(3.0, muCl / 20.0),
            min(3.0, iqrCl / 15.0),
            min(1.0, nComma.toDouble() / max(1.0, nD / 15.0)),
            min(1.0, nPer.toDouble() / max(1.0, nD / 25.0)),
            min(1.0, nSp.toDouble() / max(1.0, nD / 15.0)),
            min(1.0, nEx.toDouble() / 4.0)
        )
        var normSq = 0.0
        for (x in v) normSq += x * x
        val denom = max(1e-6, sqrt(normSq))
        return FloatArray(8) { idx -> (v[idx] / denom).toFloat() }
    }

    private fun dotFloat8(a: FloatArray, b: FloatArray): Double {
        var s = 0.0
        for (k in 0 until 8) {
            s += a[k].toDouble() * b[k].toDouble()
        }
        return s
    }

    private fun metaLenBucketV25(chLen: Double): Int = when {
        chLen <= 24.0 -> 0
        chLen <= 96.0 -> 1
        else -> 2
    }

    private fun numpyPercentile(values: DoubleArray, q: Double): Double {
        val n = values.size
        if (n == 0) return 0.0
        if (n == 1) return values[0]
        val sorted = values.copyOf()
        sorted.sort()
        val pos = (q / 100.0) * (n - 1).toDouble()
        val lo = floor(pos).toInt().coerceIn(0, n - 1)
        val hi = ceil(pos).toInt().coerceIn(0, n - 1)
        val frac = pos - lo.toDouble()
        return sorted[lo] + frac * (sorted[hi] - sorted[lo])
    }

    private fun numpyMedian(values: DoubleArray): Double = numpyPercentile(values, 50.0)
}
