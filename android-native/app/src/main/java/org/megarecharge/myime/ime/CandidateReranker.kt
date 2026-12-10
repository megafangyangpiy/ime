package org.megarecharge.myime.ime

import com.osfans.trime.core.CandidateProto
import org.megarecharge.myime.habit.MegaContextCollocations
import org.megarecharge.myime.habit.MegaHabitEngine

/**
 * 候选词智能重排与九宫格拼音格式化器：
 * 1. 读取输入框光标前已有真实文本（beforeCursor），结合内置 50 万中文搭配库实时纠歧（如「使出|」+ quanli -> 首选「全力」）；
 * 2. 融合 26 键物理邻键/乱序/漏键纠错候选（如 nihap/mihao -> 你好，qusnli -> 全力/权利，mingtifangzhou -> 明日方舟）；
 * 3. 融合个人本地四层习惯大脑（置顶词、跨词记忆、简拼偏好）；
 * 4. 将九宫格原始数字串实时转换为与首选词对应的纯拼音（如 ni'hao、ming'ri'fang'zhou）。
 */
object CandidateReranker {
    const val PUNCT_CANDIDATE_INDEX = -2
    private val ALPHA_WORD_REGEX = Regex("[a-z]+")
    private val SPLIT_SPACE_REGEX = Regex("[\\s']+")

    data class TypoSuggestion(
        val word: String,
        val correctedPreedit: String,
        val promoteToTop: Boolean,
    )

    data class RankedCandidate(
        val text: String,
        val rimeIndex: Int, // >= 0: Rime 原生候选; -1: 纠错/习惯直上屏候选; -2: 快捷标点
        val tag: String = "",
    )

    data class MergeOutcome(
        val candidates: List<RankedCandidate>,
        val displayPreedit: String,
    )

    fun mergeWithPreedit(
        rawInput: String,
        basePreedit: String,
        beforeCursor: String,
        rimeCandidates: List<CandidateProto>,
        typoSuggestions: List<TypoSuggestion>,
        habitEngine: MegaHabitEngine,
        collocations: MegaContextCollocations?,
        enableHabit: Boolean,
        enableContext: Boolean,
    ): MergeOutcome {
        if (rawInput.isBlank() && rimeCandidates.isEmpty()) {
            return MergeOutcome(emptyList(), basePreedit)
        }

        val rimeIndexByText = HashMap<String, Int>(rimeCandidates.size * 2)
        rimeCandidates.forEachIndexed { idx, c ->
            if (!rimeIndexByText.containsKey(c.text)) {
                rimeIndexByText[c.text] = idx
            }
        }

        val boosts = if (enableHabit && rawInput.isNotBlank()) {
            habitEngine.queryBoosts(rawInput, beforeCursor, enableContext)
        } else {
            emptyList()
        }

        val result = ArrayList<RankedCandidate>(rimeCandidates.size + typoSuggestions.size + boosts.size)
        val seen = HashSet<String>()
        var chosenPreedit = basePreedit

        // 1. 用户显式置顶词 / 高置信度个人习惯搭配
        for (h in boosts) {
            if (h.score < 120.0) continue
            if (seen.add(h.word)) {
                val rIdx = rimeIndexByText[h.word] ?: -1
                result += RankedCandidate(h.word, rIdx, if (h.pinned) "顶" else h.source)
            }
        }

        // 计算当前主词目标长度（避免单字靠搭配越级挤掉完整多字词，如打 quanli 时只让 >=2 字候选参与前文搭配夺冠）
        val maxPrimaryWordLen = maxOf(
            rimeCandidates.take(6).maxOfOrNull { it.text.length } ?: 1,
            typoSuggestions.filter { it.promoteToTop }.maxOfOrNull { it.word.length } ?: 1,
        )
        val minEligibleLen = if (maxPrimaryWordLen >= 2) 2 else 1

        // 2. 光标前已输出文本（beforeCursor）实时上下文搭配置顶（如「使出|」+ quanli -> 全力，「保证合法|」+ quanli -> 权利）
        if (enableContext && collocations != null && collocations.isReady && beforeCursor.isNotBlank()) {
            data class CtxHit(val word: String, val rimeIdx: Int, val ctxScore: Int, val preeditOverride: String?)

            val ctxHits = ArrayList<CtxHit>()
            // 扫描前 14 个原生同音候选
            rimeCandidates.take(14).forEachIndexed { idx, c ->
                if (c.text.length >= minEligibleLen) {
                    val sc = collocations.scoreCandidate(beforeCursor, c.text)
                    // 越靠前的 Rime 候选给少量基础先验分，同搭配强度下保持自然词频序
                    if (sc >= 320) {
                        ctxHits += CtxHit(c.text, idx, sc + (14 - idx) * 3, null)
                    }
                }
            }
            // 同时扫描高置信度拼写纠错候选（支持「使出|」+ 打错成 qusnli 依然置顶「全力」！）
            for (ts in typoSuggestions) {
                if (ts.word.length >= minEligibleLen) {
                    val sc = collocations.scoreCandidate(beforeCursor, ts.word)
                    if (sc >= 360) {
                        val rIdx = rimeIndexByText[ts.word] ?: -1
                        ctxHits += CtxHit(ts.word, rIdx, sc, ts.correctedPreedit)
                    }
                }
            }

            ctxHits.sortByDescending { it.ctxScore }
            for (hit in ctxHits) {
                if (seen.add(hit.word)) {
                    if (result.isEmpty() && hit.preeditOverride != null) {
                        chosenPreedit = hit.preeditOverride
                    }
                    result += RankedCandidate(hit.word, hit.rimeIdx, "境")
                }
            }
        }

        // 3. 强拼写纠错候选置顶（当原编码拼不通如 qusnli/nihap/nhiao，或原首选无法覆盖整串如 mihao/mingtifangzhou 时）
        for (ts in typoSuggestions) {
            if (!ts.promoteToTop) continue
            if (seen.add(ts.word)) {
                if (result.isEmpty() && ts.correctedPreedit.isNotBlank()) {
                    chosenPreedit = ts.correctedPreedit
                }
                val rIdx = rimeIndexByText[ts.word] ?: -1
                result += RankedCandidate(ts.word, rIdx, "纠")
            }
        }

        // 4. Rime 第 1 个主候选
        rimeCandidates.take(1).forEachIndexed { idx, c ->
            if (seen.add(c.text)) {
                result += RankedCandidate(c.text, idx)
            }
        }

        // 5. 柔性邻键容错备选（当原输入本身合法如 nuhao->怒号 / quanlu->全路 时，将高概率邻键整词如 你好 / 全力 放在第 2~3 位方便手滑秒选）
        for (ts in typoSuggestions) {
            if (ts.promoteToTop) continue
            if (seen.add(ts.word)) {
                val rIdx = rimeIndexByText[ts.word] ?: -1
                result += RankedCandidate(ts.word, rIdx, "纠")
            }
        }

        // 6. 其余 Rime 候选
        rimeCandidates.forEachIndexed { idx, c ->
            if (seen.add(c.text)) {
                result += RankedCandidate(c.text, idx)
            }
        }

        // 7. 个人低分纠错历史兜底
        for (h in boosts) {
            if (seen.add(h.word)) {
                result += RankedCandidate(h.word, -1, h.source)
            }
        }

        return MergeOutcome(result, chosenPreedit)
    }

    private val T9_MAP = mapOf(
        '2' to "abc",
        '3' to "def",
        '4' to "ghi",
        '5' to "jkl",
        '6' to "mno",
        '7' to "pqrs",
        '8' to "tuv",
        '9' to "wxyz",
    )

    private val VALID_SYLLABLES = setOf(
        "a", "ai", "an", "ang", "ao",
        "ba", "bai", "ban", "bang", "bao", "bei", "ben", "beng", "bi", "bian", "biao", "bie", "bin", "bing", "bo", "bu",
        "ca", "cai", "can", "cang", "cao", "ce", "cen", "ceng", "cha", "chai", "chan", "chang", "chao", "che", "chen", "cheng", "chi", "chong", "chou", "chu", "chuai", "chuan", "chuang", "chui", "chun", "chuo", "ci", "cong", "cou", "cu", "cuan", "cui", "cun", "cuo",
        "da", "dai", "dan", "dang", "dao", "de", "dei", "den", "deng", "di", "dian", "diao", "die", "ding", "diu", "dong", "dou", "du", "duan", "dui", "dun", "duo",
        "e", "ei", "en", "eng", "er",
        "fa", "fan", "fang", "fei", "fen", "feng", "fo", "fou", "fu",
        "ga", "gai", "gan", "gang", "gao", "ge", "gei", "gen", "geng", "gong", "gou", "gu", "gua", "guai", "guan", "guang", "gui", "gun", "guo",
        "ha", "hai", "han", "hang", "hao", "he", "hei", "hen", "heng", "hong", "hou", "hu", "hua", "huai", "huan", "huang", "hui", "hun", "huo",
        "ji", "jia", "jian", "jiang", "jiao", "jie", "jin", "jing", "jiong", "jiu", "ju", "juan", "jue", "jun",
        "ka", "kai", "kan", "kang", "kao", "ke", "ken", "keng", "kong", "kou", "ku", "kua", "kuai", "kuan", "kuang", "kui", "kun", "kuo",
        "la", "lai", "lan", "lang", "lao", "le", "lei", "leng", "li", "lia", "lian", "liang", "liao", "lie", "lin", "ling", "liu", "long", "lou", "lu", "lv", "luan", "lue", "lve", "lun", "luo",
        "ma", "mai", "man", "mang", "mao", "me", "mei", "men", "meng", "mi", "mian", "miao", "mie", "min", "ming", "miu", "mo", "mou", "mu",
        "na", "nai", "nan", "nang", "nao", "ne", "nei", "nen", "neng", "ni", "nian", "niang", "niao", "nie", "nin", "ning", "niu", "nong", "nou", "nu", "nv", "nuan", "nue", "nve", "nuo",
        "o", "ou",
        "pa", "pai", "pan", "pang", "pao", "pei", "pen", "peng", "pi", "pian", "piao", "pie", "pin", "ping", "po", "pou", "pu",
        "qi", "qia", "qian", "qiang", "qiao", "qie", "qin", "qing", "qiong", "qiu", "qu", "quan", "que", "qun",
        "ran", "rang", "rao", "re", "ren", "reng", "ri", "rong", "rou", "ru", "ruan", "rui", "run", "ruo",
        "sa", "sai", "san", "sang", "sao", "se", "sen", "seng", "sha", "shai", "shan", "shang", "shao", "she", "shei", "shen", "sheng", "shi", "shou", "shu", "shua", "shuai", "shuan", "shuang", "shui", "shun", "shuo", "si", "song", "sou", "su", "suan", "sui", "sun", "suo",
        "ta", "tai", "tan", "tang", "tao", "te", "teng", "ti", "tian", "tiao", "tie", "ting", "tong", "tou", "tu", "tuan", "tui", "tun", "tuo",
        "wa", "wai", "wan", "wang", "wei", "wen", "weng", "wo", "wu",
        "xi", "xia", "xian", "xiang", "xiao", "xie", "xin", "xing", "xiong", "xiu", "xu", "xuan", "xue", "xun",
        "ya", "yan", "yang", "yao", "ye", "yi", "yin", "ying", "yo", "yong", "you", "yu", "yuan", "yue", "yun",
        "za", "zai", "zan", "zang", "zao", "ze", "zei", "zen", "zeng", "zha", "zhai", "zhan", "zhang", "zhao", "zhe", "zhei", "zhen", "zheng", "zhi", "zhong", "zhou", "zhu", "zhua", "zhuai", "zhuan", "zhuang", "zhui", "zhun", "zhuo", "zi", "zong", "zou", "zu", "zuan", "zui", "zun", "zuo",
    )

    fun isValidSyllable(s: String): Boolean = s in VALID_SYLLABLES

    fun formatT9Preedit(rawPreedit: String, topComment: String): String {
        val trimmed = rawPreedit.trim()
        if (trimmed.isEmpty()) return ""
        val parts = trimmed.split(SPLIT_SPACE_REGEX).filter { it.isNotEmpty() }
        if (parts.none { seg -> seg.any { it in '2'..'9' } }) {
            return parts.joinToString("'")
        }
        val commentSyls = ALPHA_WORD_REGEX.findAll(topComment.lowercase()).map { it.value }.toList()
        var sylIdx = 0
        val mapped = parts.map { seg ->
            if (seg.none { it in '2'..'9' }) {
                sylIdx++
                seg
            } else if (sylIdx < commentSyls.size) {
                val target = commentSyls[sylIdx++]
                if (seg.length < target.length) target.take(seg.length) else target
            } else {
                bestT9Prefix(seg)
            }
        }
        return mapped.joinToString("'")
    }

    private fun bestT9Prefix(digits: String): String {
        val clean = digits.filter { it in '2'..'9' }
        if (clean.isEmpty()) return digits
        var current = listOf("")
        for (ch in clean) {
            val letters = T9_MAP[ch] ?: continue
            val next = ArrayList<String>(current.size * letters.length)
            for (prefix in current) {
                for (l in letters) {
                    val cand = prefix + l
                    if (VALID_SYLLABLES.any { it.startsWith(cand) }) {
                        next += cand
                    }
                }
            }
            if (next.isEmpty()) break
            current = next
        }
        return current.firstOrNull { it in VALID_SYLLABLES } ?: current.firstOrNull().orEmpty()
    }

    fun extractT9Syllables(digits: String): List<String> {
        val clean = digits.filter { it in '2'..'9' }
        if (clean.isEmpty()) return emptyList()
        val found = LinkedHashSet<String>()
        val maxLen = minOf(clean.length, 6)
        for (len in maxLen downTo 1) {
            val sub = clean.substring(0, len)
            var current = listOf("")
            for (ch in sub) {
                val letters = T9_MAP[ch] ?: continue
                val next = ArrayList<String>(current.size * letters.length)
                for (prefix in current) {
                    for (l in letters) {
                        val cand = prefix + l
                        if (VALID_SYLLABLES.any { it.startsWith(cand) }) {
                            next += cand
                        }
                    }
                }
                current = next
                if (current.isEmpty()) break
            }
            for (c in current) {
                if (c in VALID_SYLLABLES) found += c
            }
        }
        return found.take(14).toList()
    }
}
