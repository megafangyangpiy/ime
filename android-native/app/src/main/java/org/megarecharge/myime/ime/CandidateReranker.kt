package org.megarecharge.myime.ime

import com.osfans.trime.core.CandidateProto
import org.megarecharge.myime.habit.MegaHabitEngine

/**
 * 候选词智能重排器：
 * 将 Rime（373M 万象语法模型）候选与本地四层习惯大脑（L1 词频 / L2 光标前文上下文 / L3 简拼 / L4 纠错）融合，
 * 并为九宫格提供左侧有效汉语拼音音节筛选列表。
 */
object CandidateReranker {
    const val PUNCT_CANDIDATE_INDEX = -2

    data class RankedCandidate(
        val text: String,
        val rimeIndex: Int, // >= 0 表示可直接在 Rime 内选词；-1 表示由习惯大脑直接上屏
        val tag: String = "",
    )

    fun merge(
        rawInput: String,
        beforeCursor: String,
        rimeCandidates: List<CandidateProto>,
        habitEngine: MegaHabitEngine,
        enableHabit: Boolean,
        enableContext: Boolean,
    ): List<RankedCandidate> {
        if (!enableHabit || rawInput.isBlank()) {
            return rimeCandidates.mapIndexed { idx, c -> RankedCandidate(c.text, idx) }
        }

        val boosts = habitEngine.queryBoosts(rawInput, beforeCursor, enableContext)
        if (boosts.isEmpty()) {
            return rimeCandidates.mapIndexed { idx, c -> RankedCandidate(c.text, idx) }
        }

        val rimeIndexByText = HashMap<String, Int>(rimeCandidates.size * 2)
        rimeCandidates.forEachIndexed { idx, c ->
            if (!rimeIndexByText.containsKey(c.text)) {
                rimeIndexByText[c.text] = idx
            }
        }

        val result = ArrayList<RankedCandidate>(rimeCandidates.size + boosts.size)
        val seen = HashSet<String>()

        // 1. 强上下文命中 / 置顶 / 高频简拼直接提至前排
        for (h in boosts) {
            if (h.score < 110.0) continue
            if (seen.add(h.word)) {
                val rIdx = rimeIndexByText[h.word] ?: -1
                result += RankedCandidate(h.word, rIdx, if (h.pinned) "顶" else h.source)
            }
        }

        // 2. 补充 Rime 主候选（保持 373M 语法模型原生整句排序）
        rimeCandidates.forEachIndexed { idx, c ->
            if (seen.add(c.text)) {
                result += RankedCandidate(c.text, idx)
            }
        }

        // 3. 兜底加入中低分习惯纠错候选
        for (h in boosts) {
            if (seen.add(h.word)) {
                result += RankedCandidate(h.word, -1, h.source)
            }
        }

        return result
    }

    // 九宫格数字到字母映射，用于生成左侧独立拼音切分锁定列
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

    /** 根据当前 T9 数字串计算左侧拼音筛选列的有效首音节列表（按长度降序，优先完整音节）。 */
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
