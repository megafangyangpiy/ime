package org.megarecharge.myime.ime

import kotlin.math.abs

/**
 * 手机 26 键全拼智能纠错猜测器（物理邻键误触 + 双手顺序颠倒 + 连按重码 + 漏韵母）：
 * - 结合用户在每个键帽上的真实落点偏移 (normDx, normDy) 计算邻键误触概率；
 * - 通过动态规划验证候选拼写能否 100% 切分为合法完整汉语拼音音节；
 * - 典型纠正：
 *   nihap / nohao / mihao / nhiao / niihao -> nihao (你好)
 *   qusnli / wuanli / quanlo / qunali -> quanli (全力 / 权利)
 *   shemme / shwnme -> shenme (什么)
 *   mingtifangzhou / mingrufangzhou -> mingrifangzhou (明日方舟)
 */
object QwertyTypoCorrector {

    data class Neighbor(val ch: Char, val dirX: Float, val dirY: Float)

    data class AltSpelling(
        val code: String,
        val syllableCount: Int,
        val score: Int,
    )

    data class Analysis(
        val rawIsBroken: Boolean,
        val rawSyllableCount: Int,
        val alternatives: List<AltSpelling>,
    )

    // 标准 26 键物理邻键及相对方向向量 (dirX: 左负右正, dirY: 上负下正)
    private val NEIGHBORS: Map<Char, List<Neighbor>> = mapOf(
        'q' to listOf(Neighbor('w', 1f, 0f), Neighbor('a', 0.3f, 1f)),
        'w' to listOf(Neighbor('q', -1f, 0f), Neighbor('e', 1f, 0f), Neighbor('a', -0.4f, 1f), Neighbor('s', 0.3f, 1f)),
        'e' to listOf(Neighbor('w', -1f, 0f), Neighbor('r', 1f, 0f), Neighbor('s', -0.4f, 1f), Neighbor('d', 0.3f, 1f)),
        'r' to listOf(Neighbor('e', -1f, 0f), Neighbor('t', 1f, 0f), Neighbor('d', -0.4f, 1f), Neighbor('f', 0.3f, 1f)),
        't' to listOf(Neighbor('r', -1f, 0f), Neighbor('y', 1f, 0f), Neighbor('f', -0.4f, 1f), Neighbor('g', 0.3f, 1f)),
        'y' to listOf(Neighbor('t', -1f, 0f), Neighbor('u', 1f, 0f), Neighbor('g', -0.4f, 1f), Neighbor('h', 0.3f, 1f)),
        'u' to listOf(Neighbor('y', -1f, 0f), Neighbor('i', 1f, 0f), Neighbor('h', -0.4f, 1f), Neighbor('j', 0.3f, 1f)),
        'i' to listOf(Neighbor('u', -1f, 0f), Neighbor('o', 1f, 0f), Neighbor('j', -0.4f, 1f), Neighbor('k', 0.3f, 1f)),
        'o' to listOf(Neighbor('i', -1f, 0f), Neighbor('p', 1f, 0f), Neighbor('k', -0.4f, 1f), Neighbor('l', 0.3f, 1f)),
        'p' to listOf(Neighbor('o', -1f, 0f), Neighbor('l', -0.5f, 1f)),

        'a' to listOf(Neighbor('s', 1f, 0f), Neighbor('q', -0.3f, -1f), Neighbor('w', 0.4f, -1f), Neighbor('z', 0.5f, 1f)),
        's' to listOf(Neighbor('a', -1f, 0f), Neighbor('d', 1f, 0f), Neighbor('w', -0.3f, -1f), Neighbor('e', 0.4f, -1f), Neighbor('z', -0.4f, 1f), Neighbor('x', 0.4f, 1f)),
        'd' to listOf(Neighbor('s', -1f, 0f), Neighbor('f', 1f, 0f), Neighbor('e', -0.3f, -1f), Neighbor('r', 0.4f, -1f), Neighbor('x', -0.4f, 1f), Neighbor('c', 0.4f, 1f)),
        'f' to listOf(Neighbor('d', -1f, 0f), Neighbor('g', 1f, 0f), Neighbor('r', -0.3f, -1f), Neighbor('t', 0.4f, -1f), Neighbor('c', -0.4f, 1f), Neighbor('v', 0.4f, 1f)),
        'g' to listOf(Neighbor('f', -1f, 0f), Neighbor('h', 1f, 0f), Neighbor('t', -0.3f, -1f), Neighbor('y', 0.4f, -1f), Neighbor('v', -0.4f, 1f), Neighbor('b', 0.4f, 1f)),
        'h' to listOf(Neighbor('g', -1f, 0f), Neighbor('j', 1f, 0f), Neighbor('y', -0.3f, -1f), Neighbor('u', 0.4f, -1f), Neighbor('b', -0.4f, 1f), Neighbor('n', 0.4f, 1f)),
        'j' to listOf(Neighbor('h', -1f, 0f), Neighbor('k', 1f, 0f), Neighbor('u', -0.3f, -1f), Neighbor('i', 0.4f, -1f), Neighbor('n', -0.4f, 1f), Neighbor('m', 0.4f, 1f)),
        'k' to listOf(Neighbor('j', -1f, 0f), Neighbor('l', 1f, 0f), Neighbor('i', -0.3f, -1f), Neighbor('o', 0.4f, -1f), Neighbor('m', -0.5f, 1f)),
        'l' to listOf(Neighbor('k', -1f, 0f), Neighbor('o', -0.3f, -1f), Neighbor('p', 0.5f, -1f)),

        'z' to listOf(Neighbor('x', 1f, 0f), Neighbor('a', -0.4f, -1f), Neighbor('s', 0.4f, -1f)),
        'x' to listOf(Neighbor('z', -1f, 0f), Neighbor('c', 1f, 0f), Neighbor('s', -0.4f, -1f), Neighbor('d', 0.4f, -1f)),
        'c' to listOf(Neighbor('x', -1f, 0f), Neighbor('v', 1f, 0f), Neighbor('d', -0.4f, -1f), Neighbor('f', 0.4f, -1f)),
        'v' to listOf(Neighbor('c', -1f, 0f), Neighbor('b', 1f, 0f), Neighbor('f', -0.4f, -1f), Neighbor('g', 0.4f, -1f)),
        'b' to listOf(Neighbor('v', -1f, 0f), Neighbor('n', 1f, 0f), Neighbor('g', -0.4f, -1f), Neighbor('h', 0.4f, -1f)),
        'n' to listOf(Neighbor('b', -1f, 0f), Neighbor('m', 1f, 0f), Neighbor('h', -0.4f, -1f), Neighbor('j', 0.4f, -1f)),
        'm' to listOf(Neighbor('n', -1f, 0f), Neighbor('j', -0.4f, -1f), Neighbor('k', 0.4f, -1f)),
    )

    private val HIGH_FREQ_CONFUSIONS = setOf(
        "nm", "mn", "io", "oi", "op", "po", "as", "sa", "er", "re",
        "rt", "tr", "ui", "iu", "qw", "wq", "kl", "lk", "gh", "hg", "bn", "nb", "cv", "vc",
    )

    private val TRAILING_INITIALS = setOf(
        "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
        "j", "q", "x", "r", "z", "c", "s", "y", "w", "zh", "ch", "sh",
    )

    /** 计算完整合法拼音音节最小切分数；若无法切分为合法完整音节则返回 -1。 */
    fun minCompleteSyllables(code: String): Int {
        val n = code.length
        if (n == 0) return 0
        val dp = IntArray(n + 1) { 999 }
        dp[0] = 0
        for (i in 0 until n) {
            val cur = dp[i]
            if (cur >= 999) continue
            val maxLen = minOf(6, n - i)
            for (len in 1..maxLen) {
                val sub = code.substring(i, i + len)
                if (CandidateReranker.isValidSyllable(sub)) {
                    if (cur + 1 < dp[i + len]) {
                        dp[i + len] = cur + 1
                    }
                }
            }
        }
        return if (dp[n] < 999) dp[n] else -1
    }

    /** 允许末尾带一个尚未打完的声母（如 niha + p 不算断在中间，但 qusnli 断在中间）。 */
    private fun canSegmentWithTrailingInitial(code: String): Boolean {
        if (minCompleteSyllables(code) > 0) return true
        for (initLen in 1..2) {
            if (code.length > initLen) {
                val tail = code.substring(code.length - initLen)
                if (tail in TRAILING_INITIALS && minCompleteSyllables(code.substring(0, code.length - initLen)) > 0) {
                    return true
                }
            }
        }
        return false
    }

    fun analyze(
        rawInput: String,
        touchSamples: List<Triple<Char, Float, Float>>,
    ): Analysis {
        val code = rawInput.lowercase()
        val n = code.length
        if (n !in 3..16 || code.any { it !in 'a'..'z' }) {
            return Analysis(false, 0, emptyList())
        }

        val rawCompleteSyls = minCompleteSyllables(code)
        val rawValidWithTail = canSegmentWithTrailingInitial(code)
        // 若既不是完整音节串、甚至连「前缀完整音节 + 末尾单声母」都拼不通（如 qusnli、shemme、nhiao、niihao），必为误触！
        // 或者完整音节切分不存在（如 nihap）也极可能是末尾韵母误触（o->p）
        val rawIsBroken = rawCompleteSyls < 0

        val bestByCode = HashMap<String, AltSpelling>(24)

        fun consider(alt: String, baseScore: Int) {
            if (alt == code) return
            val syls = minCompleteSyllables(alt)
            if (syls <= 0) return
            // 音节越紧凑越自然（如 quan+li 2音节 优于 wu+an+li 3音节）
            val compactBonus = (6 - syls).coerceAtLeast(0) * 18
            val total = baseScore + compactBonus + (if (!rawValidWithTail) 40 else 0)
            val prev = bestByCode[alt]
            if (prev == null || total > prev.score) {
                bestByCode[alt] = AltSpelling(alt, syls, total)
            }
        }

        // 1. 邻键误触替换（结合手指真实触控偏移方向加分）
        val chars = code.toCharArray()
        for (i in 0 until n) {
            val orig = chars[i]
            val neighbors = NEIGHBORS[orig] ?: continue
            val sample = touchSamples.getOrNull(i)
            val dx = sample?.second ?: 0f
            val dy = sample?.third ?: 0f

            for (nb in neighbors) {
                chars[i] = nb.ch
                val alt = String(chars)
                var sc = 100
                // 手指落点刚好偏向该邻键方向：强力加权
                val dot = dx * nb.dirX + dy * nb.dirY
                if (dot > 0.12f) {
                    sc += (dot * 90f).toInt().coerceAtMost(55)
                }
                if (abs(dx) > 0.28f || abs(dy) > 0.28f) {
                    sc += 18
                }
                if ("$orig${nb.ch}" in HIGH_FREQ_CONFUSIONS) {
                    sc += 20
                }
                // 句末韵母误触（如 nihap -> nihao, quanlo -> quanli）非常高频
                if (i == n - 1) sc += 12
                consider(alt, sc)
            }
            chars[i] = orig
        }

        // 2. 相邻字母顺序颠倒（如 nhiao / niaho -> nihao, qunali -> quanli, shneme -> shenme）
        for (i in 0 until n - 1) {
            if (code[i] == code[i + 1]) continue
            val swapped = buildString(n) {
                append(code, 0, i)
                append(code[i + 1])
                append(code[i])
                append(code, i + 2, n)
            }
            consider(swapped, 128)
        }

        // 3. 拇指连按多出一个重复字母（如 niihao / nihaao -> nihao, quaanli -> quanli）
        for (i in 0 until n - 1) {
            if (code[i] == code[i + 1]) {
                val dedup = code.removeRange(i, i + 1)
                if (dedup.length >= 2) {
                    consider(dedup, 138)
                }
            }
        }

        // 4. 常见漏按后鼻音 g / 介音 u,i,n（如 zhogguo -> zhongguo, pengyo -> pengyou）
        if (n in 4..12 && rawIsBroken) {
            for (i in 1..n) {
                for (ins in charArrayOf('n', 'g', 'u', 'i', 'o', 'a', 'e')) {
                    val inserted = StringBuilder(n + 1).append(code, 0, i).append(ins).append(code, i, n).toString()
                    consider(inserted, 92)
                }
            }
        }

        val sorted = bestByCode.values
            .sortedByDescending { it.score }
            .take(4)

        return Analysis(
            rawIsBroken = rawIsBroken,
            rawSyllableCount = if (rawCompleteSyls > 0) rawCompleteSyls else 99,
            alternatives = sorted,
        )
    }
}
