package org.megarecharge.myime.ime

/**
 * 动态拼音热区预测器（类似微信输入法 / 搜狗 / Gboard 的隐形动态热区黑科技）：
 *
 * 在手机 26 键小屏幕上，根据当前已输入的拼音前缀实时微调邻键的隐形命中权重：
 * - 不可能出现的韵母组合（如 n+o、j/q/x+o、w+i、g/k/h/f+i、qu+o）大幅收缩热区，
 *   把边缘触点自动吸附给旁边合法的高频字母（如 i / u / o / a）；
 * - 合法但高频差距明显的邻键（如 l/n/d/t/b/p/m/j/q/x 后接 i 远高于 u/o），在键帽边缘适度偏向高频字母，
 *   同时完整保留键帽中心点按（想打 nu/lu/shu 点中间照样精准打出）以及全声母简拼（如 nh/mrfz）。
 */
object PinyinHitboxPredictor {

    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'v')

    private val ALL_SYLLABLES = listOf(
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

    private val VALID_PREFIXES: HashSet<String> = HashSet<String>(1024).apply {
        for (s in ALL_SYLLABLES) {
            for (len in 1..s.length) {
                add(s.substring(0, len))
            }
        }
    }

    /** 高频核心前缀（用于区分同为合法邻键时的强弱偏向，例如 ni > nu、li > lu > lo、shi > shu > sho、wo > wu）。 */
    private val HIGH_FREQ_PREFIXES: Set<String> = setOf(
        "ni", "li", "ji", "qi", "xi", "di", "ti", "bi", "pi", "mi", "zi", "ci", "si", "ri",
        "shi", "zhi", "chi", "yi", "wo", "wu", "we", "wa", "de", "le", "ge", "ke", "he", "me", "ne", "ze", "zhe", "she", "che",
        "ha", "ba", "da", "ta", "na", "la", "ma", "fa", "ga", "ka", "za", "ca", "sa", "sha", "zha", "cha", "ya",
        "gu", "ku", "hu", "fu", "bu", "du", "tu", "zu", "cu", "su", "zhu", "shu", "chu", "ru", "yu", "qu", "ju", "xu",
        "hao", "dao", "yao", "gao", "lao", "mao", "bao", "zhao", "shao", "xiao", "jiao", "qiao", "liao", "diao", "tiao",
        "hai", "zai", "lai", "kai", "gai", "mai", "bai", "dai", "tai", "wai", "cai",
        "han", "gan", "kan", "man", "ban", "dan", "tan", "nan", "lan", "fan", "wan", "yan", "zan", "can", "san", "shan", "zhan", "chan",
        "hen", "gen", "ken", "men", "ben", "fen", "wen", "ren", "zen", "cen", "sen", "shen", "zhen", "chen",
        "jin", "qin", "xin", "lin", "min", "bin", "nin", "pin", "yin",
        "jing", "qing", "xing", "ling", "ming", "ding", "ting", "bing", "ping", "ning", "ying",
        "jian", "qian", "xian", "lian", "mian", "dian", "tian", "bian", "pian", "nian",
        "quan", "juan", "xuan", "yuan", "guan", "kuan", "huan", "duan", "tuan", "nuan", "luan", "zhuan", "chuan", "shuan", "suan", "zuan",
        "guo", "kuo", "huo", "duo", "tuo", "nuo", "luo", "zuo", "cuo", "suo", "zhuo", "shuo", "ruo",
        "gui", "kui", "hui", "dui", "tui", "zui", "cui", "sui", "zhui", "chui", "shui", "rui",
        "mei", "bei", "pei", "fei", "dei", "nei", "lei", "gei", "hei", "wei", "shei", "zhei",
        "you", "dou", "tou", "lou", "gou", "kou", "hou", "zhou", "chou", "shou", "rou", "zou", "cou", "sou",
        "dong", "tong", "nong", "long", "gong", "kong", "hong", "zhong", "chong", "rong", "zong", "cong", "song", "yong",
        "fang", "bang", "pang", "mang", "dang", "tang", "nang", "lang", "gang", "kang", "hang", "zhang", "chang", "shang", "rang", "zang", "cang", "sang", "wang", "yang",
        "feng", "beng", "peng", "meng", "deng", "teng", "neng", "leng", "geng", "keng", "heng", "zheng", "cheng", "sheng", "reng", "zeng", "ceng", "seng", "weng",
        "liu", "jiu", "qiu", "xiu", "niu", "diu", "miu",
        "qua", "jua", "xua", "gua", "kua", "hua", "zhua", "shua",
        "nia", "lia", "jia", "qia", "xia", "dia", "tia", "bia", "pia", "mia",
    )

    /**
     * 计算在当前已输入拼音 [rawInput] 后，按下字母 [ch] 的热区距离偏移权重（单位：键帽宽度的比例）。
     * 正值 = 吸引触点（扩大隐形热区）；负值 = 排斥触点（收缩不可能韵母的热区）。
     */
    fun hitBiasRatio(rawInput: String, ch: Char): Float {
        if (rawInput.isEmpty() || ch !in 'a'..'z') return 0f
        val code = rawInput.lowercase()
        if (code.any { it !in 'a'..'z' }) return 0f

        val (tail, isIncomplete) = extractActiveTail(code)
        if (tail.isEmpty()) return if (ch == 'v') -0.25f else 0f

        val extended = tail + ch
        val canExtend = extended in VALID_PREFIXES

        if (isIncomplete) {
            if (canExtend) {
                return when {
                    extended in HIGH_FREQ_PREFIXES -> 0.24f
                    ch in VOWELS -> 0.14f
                    else -> 0.12f
                }
            }
            // 当前音节还没打完（例如 n / j / q / x / w / g / k / h / f / qu），而 ch 是完全不可能拼通的韵母（如 no/jo/qo/xo/wi/gi/ki/hi/fi）
            if (ch in VOWELS) {
                return -0.34f
            }
            // 辅音保持 0，完整兼容声母简拼（如 nh、mrfz、bzhf）
            return 0f
        } else {
            // 当前已构成完整音节（如 ni / ha / quan / ming）：
            // 若 ch 能顺延成高频韵尾（如 ha+o->hao, ni+n->nin, ni+u->niu, qua+n->quan），给温和加成
            if (canExtend) {
                return if (extended in HIGH_FREQ_PREFIXES) 0.14f else 0.08f
            }
            if (ch == 'v') return -0.24f
            return 0f
        }
    }

    /** 提取末尾正在拼写的音节片段，并判断该片段是否尚未成音节（必须续拼）。 */
    private fun extractActiveTail(code: String): Pair<String, Boolean> {
        val n = code.length
        val maxTry = minOf(5, n)
        // 优先找最合理的未完成尾巴：前面部分能完整切分为合法音节，末尾片段是合法前缀
        for (len in 1..maxTry) {
            val tail = code.substring(n - len)
            if (tail !in VALID_PREFIXES) continue
            val prefix = code.substring(0, n - len)
            if (prefix.isEmpty() || QwertyTypoCorrector.minCompleteSyllables(prefix) > 0) {
                val complete = CandidateReranker.isValidSyllable(tail)
                return tail to !complete
            }
        }
        // 兜底：取末尾 1~2 个字符作为片段
        val last2 = if (n >= 2) code.substring(n - 2) else code
        if (last2 in VALID_PREFIXES) {
            return last2 to !CandidateReranker.isValidSyllable(last2)
        }
        val last1 = code.substring(n - 1)
        return last1 to !CandidateReranker.isValidSyllable(last1)
    }
}
