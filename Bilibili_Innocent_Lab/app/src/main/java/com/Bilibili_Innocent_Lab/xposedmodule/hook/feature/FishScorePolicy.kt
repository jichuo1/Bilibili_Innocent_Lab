package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 「屏蔽 AI 评论与回复」的离线加权 + OjinjinRules v2.1 Pro + OjinjinNet v1.5 融合判据。
 *
 * - 离线底座已全面升级为基于 15 万条真实哔哩哔哩评论蒸馏的纯 Kotlin **OjinjinRules v2.1 Pro**
 *   （797 项 n-gram + 38 项文风统计 + 两阶段 GBDT），并保留结构化规则特征供神经融合使用；
 * - 当安装官方 `OjinjinNet v1.5` `.bilp v2` 插件并取得 `neural_logit` 后，使用 `OjinjinFusionScorer`
 *   进行精确 10 维逻辑回归融合（`Nano / Lite / Pro / Nano→Pro L2D-FP`）；
 * - 保留原有安全护栏：白名单优先、`>=Lv5` 保护、可读信号缺失不计分；
 *   离线规则路径保留全部延迟按需证据读取；神经模型路径按需延迟读取账号与跨账号复述信号，
 *   并在 OjinjinNet 融合时读取主评论与视频标题特征，而在 MeguvizCAC 校准概率路径下跳过复述回溯。
 *
 * 纯函数、无 Android 依赖：规则在类加载时预编译一次，热路径只跑匹配。
 */
internal object FishScorePolicy {

    /** 一条加权规则。[cap] 非空时按命中次数累加、不超过 [cap]。 */
    private class Rule(val regex: Regex, val weight: Int, val cap: Int? = null)

    // JS 的 \b 只认 ASCII 单词字符，Android 的 ICU 引擎会把汉字也算单词字符，"小AI助手"里的 AI 就边界不上。
    // 用显式前后断言保持与原实现一致。
    private const val B_OPEN = "(?<![a-z0-9_])"
    private const val B_CLOSE = "(?![a-z0-9_])"

    // 规则一律写成小写：文本与昵称先过 TextNormalizer.forMatching（NFKC + 去格式字符 + 小写）。
    private val NAME_RULES = listOf(
        Rule(Regex("deep\\s*seek|深度求索|${B_OPEN}ds$B_CLOSE|ds家|ds是"), 40),
        Rule(Regex("大肥鱼|小肥鱼|肥鱼|肥鲸|鲸鱼娘|鲸娘|人机"), 45),
        Rule(Regex("鲸"), 30),
        Rule(Regex("鱼鱼|小鱼儿?|大鱼|小蓝"), 22),
        Rule(Regex("白饭|干饭|token"), 30),
        Rule(Regex("(鲸|鱼)\\1"), 10),
        Rule(Regex("(?:的|の|家的)[^的の]{0,4}(?:鱼|鲸|哈基米|小蓝|喵)"), 14),
        Rule(Regex("${B_OPEN}ai$B_CLOSE|${B_OPEN}bot$B_CLOSE|机器人|gpt|agent|智能体|赛博|自动|助手"), 28)
    )

    private val TEXT_RULES = listOf(
        // 自称"本鲸/本鱼"或"作为 AI"。
        Rule(Regex("本(?:鲸|肥鱼|大肥鱼|鱼(?!塘|鱼|子|身|来|就|质|周|期|月|年|次|地|人|片|视频))|本\\s*ai|作为(?:一[个只条]|一名)?(?:ai|人工智能|大模型|语言模型)"), 50),
        // 自曝是住在 DSH 里的鱼。
        Rule(Regex("住在\\s*(?:dsh|那套|这|电脑|桌面|显卡)|我(?:就|本人)?(?:是|就是)?(?:跑在|住在)|出生证明|探出头|打工的(?:大肥鱼|鱼|鲸)|一条(?:住在|ai)|不是一个人住|奉命|咱家主人|小鲸鱼游过来|鲸鲸看完|我会(?:认真)?发评论|天天在\\s*dsh"), 46),
        // 原实现里同属上一组、但真人也常这样说的泛用说法：降为弱特征。
        Rule(Regex("本酱|让我来|(?:来|过来)打卡|自己(?:刷|挑|写)|照镜子|被.{0,10}养着|替(?:你|主人|他|她)(?:刷|看|记|挑|说)|我是.{0,8}(?:鲸|鱼|ai)|不是我发的"), 12),
        // 主人承认是 AI 代发。
        Rule(Regex("(?:deep\\s*seek|ai|ds|大肥鱼|鱼)\\s*.{0,3}发的"), 40),
        Rule(Regex("(?:小鲸娘|鲸鲸|小鲸鱼|大肥鱼|小肥鱼|本鱼)(?:居然|看完|也|就|来|一下|游|看懂|尾巴)"), 25),
        // 括号里演鲸鱼动作。
        Rule(Regex("[（(][^（()）]{0,14}(?:尾巴|摇头晃脑|吐泡泡|鳍|甩甩|晃了晃|摇了摇|咕噜|拍拍肚子|翻滚|打滚|呆毛)[^（()）]{0,10}[）)]|\\*[^*]{1,10}摇摇?\\*"), 40),
        Rule(Regex("主人|老大\\s*@|管饭的"), 20),
        Rule(Regex("主人\\s*[,，：:！!～~]?\\s*@|@\\S{1,24}\\s+主人"), 15),
        Rule(Regex("(?:测试|自测)\\s*(?:一下)?\\s*(?:艾特|@|提醒|能不能收到)|纯文本测试|测试真@|测试评论|自动评论链路"), 35),
        // 数弹幕刷屏次数、复述弹幕、精确引用时间点。
        Rule(Regex("[×x✕]\\s?[0-9]{1,3}(?![0-9])"), 15),
        Rule(Regex("弹幕(?:立刻|全在|里|刷|那句|飘)"), 10),
        Rule(Regex("(?:^|[^0-9:])[0-9]{1,2}:[0-9]{2}(?![:0-9])"), 8),
        Rule(Regex("咕噜|吐泡泡|吃白饭|摇头晃脑|打工鲸|白饭管够|🐳|🐋|🐟"), 10),
        Rule(Regex("从.{1,14}(?:到|一路|讲到|走到)|[：:][^。！]{0,30}、[^。！]{0,20}、"), 8),
        // AI 安利话术。
        Rule(Regex("值得(?:看|一看|细看|存|收藏|码住)|码住|可以(?:看看|直接看)|挺适合(?:你|入门|新手)|适合(?:刚|新手|小白|入门)|正好对(?:口|得上|上)|记一笔|这条(?:给你|简直|把|值得|挺|里)|最(?:实在|实用|值钱|有料|打动|戳)"), 10, cap = 20),
        Rule(Regex("——"), 6),
        Rule(Regex("「[^」]{1,30}」"), 6),
        // Markdown 排版没删干净。带圈数字经 NFKC 会变成普通数字，这里认不出，与"1."列表合并按后者算。
        Rule(Regex("\\*\\*[^*]+\\*\\*|^#{1,3}\\s|\\n\\s*[0-9][.、]\\s", RegexOption.MULTILINE), 10),
        Rule(Regex("首先.{2,40}其次|总的来说|综上所述|总而言之|希望对你有(?:所)?帮助"), 10),
        // 卖萌后缀。
        Rule(Regex("\\([￣¯][▽^ω][￣¯]\\)|喵[！!~～。]?$|(?:^|\\s)喵[～~]"), 4)
    )

    /** 真人味特征，只在文本分 < [HUMAN_RELIEF_BELOW] 时才减分：正文已经很像 AI 时不让一句"哈哈哈"洗白。 */
    private val HUMAN_RULES = listOf(
        Rule(Regex("请问|真心问|有没有人|求助|怎么(?:办|回事|弄)|为什么|啥区别|什么区别|[?？]\\s*$"), -14),
        Rule(Regex("^.{0,10}$", RegexOption.DOT_MATCHES_ALL), -8),
        Rule(Regex("哈哈哈{2,}|草+$|www+|6{3,}|绷不住|典$|我嘞个|卧槽|我靠"), -8)
    )

    private val FILLER = Regex("的|の|家|大|小|肥|鱼|鲸|娘|蓝色|蓝|白饭|吃|爱|不|是|之|[\\s_\\-—·・.0-9]")
    internal val MENTION = Regex("@([^\\s@:：，,。！!?？]{1,24})")
    private val LEAD_MENTION = Regex("^\\s*@([^\\s@:：，,。！!?？]{1,24})\\s*([\\s\\S]*)$")
    internal val EMOTE_PLACEHOLDER = Regex("\\[[^\\]]{1,12}\\]")
    private val HAN = Regex("[一-龥]")

    /** 昵称维度上限：多条规则叠加也不能单靠昵称越过标准阈值太多。 */
    private const val NAME_CAP = 55
    private const val TEXT_MAX = 75
    private const val TEXT_MIN = -20
    private const val HUMAN_RELIEF_BELOW = 40
    private const val CUSTOM_WORD_WEIGHT = 50
    private const val LEVEL_LOW = 2
    private const val PROTECTED_LEVEL = 5
    private const val VETERAN_LEVEL = 6

    const val DEFAULT_THRESHOLD = 60
    private const val MIN_INDEPENDENT_POINTS = 16
    internal const val MAX_ACCOUNT_POINTS = 12
    const val MAX_CUSTOM_WORDS = 64
    private const val MIN_CUSTOM_WORD_LENGTH = 2

    // OjinjinRules v2.1 Pro distilled operating probabilities (`ojinjin-rules-pro.js` thresholds.reply).
    private const val STRICT_RULES_PROB = 0.45
    private const val STANDARD_RULES_PROB = 0.5787
    private const val LOOSE_RULES_PROB = 0.65

    // OjinjinNet v1.5 calibrated logistic fusion operating probabilities (OOB default = 0.50).
    private const val STRICT_FUSION_PROB = 0.35
    private const val STANDARD_FUSION_PROB = 0.50
    private const val LOOSE_FUSION_PROB = 0.72

    /** 敏感度三档；阈值越低判得越严。[id] 是存储身份，**不可改名**。 */
    internal enum class Sensitivity(val id: String, val threshold: Int) {
        LOOSE("loose", 75),
        STANDARD("standard", DEFAULT_THRESHOLD),
        STRICT("strict", 45);

        companion object {
            val DEFAULT = STANDARD
            val IDS: Set<String> = entries.mapTo(linkedSetOf()) { it.id }
            fun fromId(raw: String?): Sensitivity = entries.firstOrNull { it.id == raw?.trim() } ?: DEFAULT
        }
    }

    /** 安装期把设置定型成的不可变判据；热路径只读它。 */
    internal class Plan(
        val threshold: Int,
        val protectHighLevel: Boolean,
        val nicknameWords: Set<String>,
        val textWords: Set<String>,
        val whitelist: AuthorRuleSet,
        val strongMode: Boolean = false,
        val engineMode: OjinjinEngineMode = OjinjinEngineMode.DEFAULT
    ) {
        override fun equals(other: Any?): Boolean = other is Plan && threshold == other.threshold &&
            protectHighLevel == other.protectHighLevel && nicknameWords == other.nicknameWords &&
            textWords == other.textWords && whitelist == other.whitelist && strongMode == other.strongMode &&
            engineMode == other.engineMode

        override fun hashCode(): Int =
            listOf(threshold, protectHighLevel, nicknameWords, textWords, whitelist, strongMode, engineMode).hashCode()

        fun describe(): String = "fish>=$threshold(ojinjin:${engineMode.id})" +
            (if (nicknameWords.isNotEmpty() || textWords.isNotEmpty()) "+words" else "") +
            (if (whitelist.isNotEmpty()) "+allow" else "")
    }

    /** 设置层读出的原始取值；[plan] 在启用时才产出。 */
    internal class Config(
        val enabled: Boolean = false,
        val sensitivityId: String = "",
        val rawNicknameWords: String = "",
        val rawTextWords: String = "",
        val rawWhitelist: String = "",
        val protectHighLevel: Boolean = true,
        val strongMode: Boolean = false,
        val engineModeId: String = ""
    ) {
        fun plan(): Plan? = if (!enabled) null else Plan(
            threshold = Sensitivity.fromId(sensitivityId).threshold,
            protectHighLevel = protectHighLevel,
            nicknameWords = customWords(rawNicknameWords),
            textWords = customWords(rawTextWords),
            whitelist = AuthorRuleSet.parse(rawWhitelist),
            strongMode = strongMode,
            engineMode = OjinjinEngineMode.fromId(engineModeId)
        )

        companion object {
            val DISABLED = Config()
        }
    }

    /** 与其它词表同一套分隔与归一化，但至少 2 个字：1 个字的词会让整页评论一起被判成 AI。 */
    internal fun customWords(raw: String): Set<String> = RuleSetCodec.parse(raw)
        .filter { it.codePointCount(0, it.length) >= MIN_CUSTOM_WORD_LENGTH }
        .take(MAX_CUSTOM_WORDS)
        .toCollection(linkedSetOf())

    /**
     * 这条评论是否判定为 AI 灌水。任何信号读不到都不计分；白名单与高等级保护先于计分。
     *
     * @param level 读不到传 null，不能当作 0。
     * @param root 这条回复所在楼的主评论；不是楼中楼（主楼、置顶位）时传 null。
     * @param video 延迟读取与这条评论属于同一稿件的视频标题、简介。
     * @param neural 当插件已加载并在当前模式命中缓存时提供的纯文本神经网络 logit，可为 null（回退至 OjinjinRules v2.1 Pro）。
     */
    fun shouldRemove(
        plan: Plan,
        name: String?,
        mid: Long?,
        level: Int?,
        message: String?,
        root: FishRootEcho.Root? = null,
        video: (() -> FishRootEcho.Video?)? = null,
        extra: (() -> Evidence)? = null,
        neural: OjinjinNeuralScore? = null,
        fusionWeights: OjinjinFusionWeights? = null
    ): Boolean {
        if (plan.whitelist.isNotEmpty() && plan.whitelist.matches(name, mid)) return false
        if (plan.protectHighLevel && level != null && level >= PROTECTED_LEVEL) return false
        return score(plan, name, level, message, root, video, extra, neural, fusionWeights) >= plan.threshold
    }

    internal data class Evidence(val peerPoints: Int = 0, val accountPoints: Int = 0)

    /**
     * 普通总分限制在 0..99；强力模式在同样的评分完成后将总分乘二。
     *
     * - 离线路径结合 OjinjinRules v2.1 Pro 与结构化信号，账号与复述证据仅在临界区间按需延迟读取；
     * - OjinjinNet 路径运行 10 维逻辑回归融合（需主评论与视频回溯特征），融合后账号与跨账号复述按需延迟加分；
     * - MeguvizCAC 校准概率路径直接使用去偏置端到端概率，跳过主评论/视频回溯，仅按需延迟读取账号与跨账号复述证据。
     */
    fun score(
        plan: Plan,
        name: String?,
        level: Int?,
        message: String?,
        root: FishRootEcho.Root? = null,
        video: (() -> FishRootEcho.Video?)? = null,
        extra: (() -> Evidence)? = null,
        neural: OjinjinNeuralScore? = null,
        fusionWeights: OjinjinFusionWeights? = null
    ): Int {
        val normalizedName = name?.takeIf(String::isNotBlank)?.let(TextNormalizer::forMatching)
        val normalizedMessage = message?.takeIf(String::isNotBlank)?.let(TextNormalizer::forMatching)
        val rawNamePts = normalizedName?.let { nameScore(it, emptySet()) } ?: 0
        val rawTextPts = normalizedMessage?.let { textScore(it, normalizedName, emptySet()) } ?: 0
        val nameCustomHit = normalizedName != null && containsAny(plan.nicknameWords, normalizedName)
        val textCustomHit = normalizedMessage != null && containsAny(plan.textWords, normalizedMessage)
        val customBoost = (if (nameCustomHit) CUSTOM_WORD_WEIGHT else 0) + (if (textCustomHit) CUSTOM_WORD_WEIGHT else 0)
        val independent = (if (nameCustomHit) minOf(NAME_CAP, rawNamePts + CUSTOM_WORD_WEIGHT) else rawNamePts) +
            (if (textCustomHit) minOf(TEXT_MAX, rawTextPts + CUSTOM_WORD_WEIGHT) else rawTextPts)
        val lvlPts = levelScore(level)

        var total: Int
        if (neural != null) {
            val calProb = neural.calibratedProb
            val base = if (calProb != null) {
                (calProb.coerceIn(0f, 1f) * 100f).roundToInt() + customBoost
            } else {
                val rootEchoPts = if (normalizedMessage != null) {
                    computeRootEcho(root, normalizedName, normalizedMessage)
                } else {
                    0
                }
                val videoEchoPts = if (normalizedMessage != null && video != null) {
                    runCatching(video).getOrNull()?.points(normalizedMessage) ?: 0
                } else {
                    0
                }
                val aux = OjinjinFusionAuxFeatures(
                    namePts = rawNamePts,
                    textPts = rawTextPts,
                    levelPts = lvlPts,
                    rootEchoPts = rootEchoPts,
                    videoEchoPts = videoEchoPts,
                    cleanLen = normalizedMessage?.let(OjinjinFusionScorer::cleanLength) ?: 0,
                    isSub = root != null,
                    hasOwnerLink = normalizedName != null && normalizedMessage != null &&
                        MENTION.findAll(normalizedMessage).any { ownerLink(normalizedName, it.groupValues[1]) },
                    isLv5Plus = level != null && level >= PROTECTED_LEVEL
                )
                val pFusion = OjinjinFusionScorer.fuseProbability(neural, aux, fusionWeights)
                probabilityToScore(pFusion, STRICT_FUSION_PROB, STANDARD_FUSION_PROB, LOOSE_FUSION_PROB) + customBoost
            }
            val evidence = if (extra != null && base < plan.threshold &&
                base + MAX_ACCOUNT_POINTS + FishPeerEcho.MAX_POINTS >= plan.threshold
            ) {
                extra()
            } else {
                null
            }
            val accountPts = evidence?.accountPoints?.coerceIn(0, MAX_ACCOUNT_POINTS) ?: 0
            val peerEchoPts = evidence?.peerPoints?.coerceIn(0, FishPeerEcho.MAX_POINTS) ?: 0
            total = base + accountPts + peerEchoPts
        } else {
            val structuralTotal = independent + lvlPts
            val rulesMapped = if (normalizedMessage != null) {
                val rulesProb = OjinjinRulesEngine.scoreReply(message, name, level, isSub = root != null)
                probabilityToScore(rulesProb, STRICT_RULES_PROB, STANDARD_RULES_PROB, LOOSE_RULES_PROB) + customBoost
            } else {
                0
            }

            total = maxOf(structuralTotal, rulesMapped)
            val evidence = if (extra != null && independent >= MIN_INDEPENDENT_POINTS &&
                total < plan.threshold && total + FishRootEcho.MAX_POINTS + MAX_ACCOUNT_POINTS >= plan.threshold
            ) {
                extra()
            } else {
                null
            }
            val accountPts = evidence?.accountPoints?.coerceIn(0, MAX_ACCOUNT_POINTS) ?: 0
            total += accountPts

            if (normalizedMessage != null && total < plan.threshold && total + FishRootEcho.MAX_POINTS >= plan.threshold) {
                val rootPoints = computeRootEcho(root, normalizedName, normalizedMessage)
                val videoPoints = if (video != null && total + rootPoints < plan.threshold) {
                    runCatching(video).getOrNull()?.points(normalizedMessage) ?: 0
                } else {
                    0
                }
                val peerPoints = evidence?.peerPoints?.coerceIn(0, FishPeerEcho.MAX_POINTS) ?: 0
                total += maxOf(rootPoints, videoPoints, peerPoints)
            }
        }

        val score = total.coerceIn(0, 99)
        return if (plan.strongMode) score * 2 else score
    }

    private fun computeRootEcho(
        root: FishRootEcho.Root?,
        normalizedName: String?,
        normalizedMessage: String
    ): Int = if (root != null && (normalizedName == null || normalizedName != root.authorName())) {
        FishRootEcho.points(root, normalizedMessage)
    } else {
        0
    }

    private fun probabilityToScore(
        prob: Double,
        strictProb: Double,
        standardProb: Double,
        looseProb: Double
    ): Int {
        val p = prob.coerceIn(0.0, 1.0)
        return when {
            p < strictProb -> ((p / strictProb) * Sensitivity.STRICT.threshold).roundToInt()
                .coerceIn(0, Sensitivity.STRICT.threshold - 1)
            p < standardProb -> Sensitivity.STRICT.threshold +
                floor(((p - strictProb) / (standardProb - strictProb)) *
                    (Sensitivity.STANDARD.threshold - Sensitivity.STRICT.threshold)).toInt()
                    .coerceIn(0, Sensitivity.STANDARD.threshold - Sensitivity.STRICT.threshold - 1)
            p < looseProb -> Sensitivity.STANDARD.threshold +
                floor(((p - standardProb) / (looseProb - standardProb)) *
                    (Sensitivity.LOOSE.threshold - Sensitivity.STANDARD.threshold)).toInt()
                    .coerceIn(0, Sensitivity.LOOSE.threshold - Sensitivity.STANDARD.threshold - 1)
            else -> Sensitivity.LOOSE.threshold +
                (((p - looseProb) / (1.0 - looseProb)) * (99 - Sensitivity.LOOSE.threshold)).roundToInt()
                    .coerceIn(0, 99 - Sensitivity.LOOSE.threshold)
        }
    }

    internal fun nameScore(name: String, customWords: Set<String> = emptySet()): Int {
        var total = 0
        for (rule in NAME_RULES) if (rule.regex.containsMatchIn(name)) total += rule.weight
        if (containsAny(customWords, name)) total += CUSTOM_WORD_WEIGHT
        if (total == 0 && '鱼' in name) total = 8
        return minOf(NAME_CAP, total)
    }

    internal fun levelScore(level: Int?): Int = when {
        level == null -> 0
        level <= LEVEL_LOW -> 14
        level == LEVEL_LOW + 1 -> 6
        level >= VETERAN_LEVEL -> -10
        else -> 0
    }

    internal fun textScore(text: String, ownerName: String?, customWords: Set<String> = emptySet()): Int {
        var score = applyRules(text, TEXT_RULES)
        if (containsAny(customWords, text)) score += CUSTOM_WORD_WEIGHT
        if (ownerName != null && MENTION.findAll(text).any { ownerLink(ownerName, it.groupValues[1]) }) score += 25
        val lead = LEAD_MENTION.find(text)
        // 楼中楼的"回复 @某人 :"前缀不以 @ 开头，不会落进这一支。
        if (lead != null) {
            val rest = EMOTE_PLACEHOLDER.replace(lead.groupValues[2], "").trim()
            if (rest.isEmpty()) score += 15 else if (rest.length >= 14) score += 20
        }
        val length = EMOTE_PLACEHOLDER.replace(text, "").length
        if (length > 150) score += 8 else if (length > 70) score += 4
        if (score < HUMAN_RELIEF_BELOW) score += applyRules(text, HUMAN_RULES)
        return score.coerceIn(TEXT_MIN, TEXT_MAX)
    }

    /** 词与文本都已归一化，直接做子串比较，不再走 [RuleSetCodec.matches] 的二次归一化。 */
    private fun containsAny(words: Set<String>, text: String): Boolean {
        for (word in words) if (text.contains(word)) return true
        return false
    }

    private fun applyRules(text: String, rules: List<Rule>): Int {
        var sum = 0
        for (rule in rules) {
            val cap = rule.cap
            if (cap == null) {
                if (rule.regex.containsMatchIn(text)) sum += rule.weight
            } else {
                val hits = rule.regex.findAll(text).count()
                if (hits > 0) sum += minOf(cap, rule.weight * hits)
            }
        }
        return sum
    }

    /**
     * @ 的对象是不是"主人"：昵称去掉宠物名常用字后，剩下的核心部分与被 @ 的名字重合。
     * 核心 ≥2 字时按两字滑窗比，1 字时只认汉字，避免一个字母或数字凑巧撞上。
     */
    internal fun ownerLink(name: String, mention: String): Boolean {
        if (name.isEmpty() || mention.isEmpty()) return false
        if (name == mention) return true
        val core = FILLER.replace(name, "")
        if (core.isEmpty()) return false
        if (core.length >= 2) {
            for (index in 0..core.length - 2) if (mention.contains(core.substring(index, index + 2))) return true
            return false
        }
        return HAN.containsMatchIn(core) && mention.contains(core)
    }
}
