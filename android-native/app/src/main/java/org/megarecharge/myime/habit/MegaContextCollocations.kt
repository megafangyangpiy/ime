package org.megarecharge.myime.habit

import android.content.Context
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.util.zip.ZipInputStream

/**
 * 内置 50 万条中文真实语料上下文搭配索引（读取光标前已上屏/粘贴/已有文本或刚发出的上一条消息实时纠歧）。
 *
 * 注意：必须打包为 collocations.zip（内含 collocations.bin），避免 Android aapt2 自动剥离 .gz 后缀导致打开失败。
 */
class MegaContextCollocations(private val context: Context) {

    @Volatile
    private var packedTable: LongArray = LongArray(0)

    val isReady: Boolean get() = packedTable.isNotEmpty()
    val loadedCount: Int get() = packedTable.size

    @Synchronized
    fun ensureLoaded() {
        if (packedTable.isNotEmpty()) return
        runCatching {
            context.assets.open("collocations.zip").use { raw ->
                ZipInputStream(BufferedInputStream(raw, 65536)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null && entry.isDirectory) {
                        entry = zis.nextEntry
                    }
                    if (entry == null) return
                    val dis = DataInputStream(BufferedInputStream(zis, 65536))
                    val count = dis.readInt()
                    if (count <= 0 || count > 2_000_000) return
                    val arr = LongArray(count)
                    var cur = 0L
                    for (i in 0 until count) {
                        var shift = 0
                        var delta = 0L
                        while (true) {
                            val b = dis.readUnsignedByte()
                            delta = delta or ((b.toLong() and 0x7FL) shl shift)
                            if ((b and 0x80) == 0) break
                            shift += 7
                        }
                        cur += delta
                        arr[i] = cur
                    }
                    packedTable = arr
                }
            }
        }
    }

    /** 查询单个 (prefix, word) 的原始搭配强度（0..255）。 */
    fun lookupPair(prefix: String, word: String): Int {
        val arr = packedTable
        if (arr.isEmpty() || prefix.isEmpty() || word.isEmpty()) return 0
        val targetKey = fnv1a56(prefix, word)
        var lo = 0
        var hi = arr.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val midEntry = arr[mid]
            val midKey = midEntry and KEY_MASK
            val cmp = java.lang.Long.compareUnsigned(midKey, targetKey)
            when {
                cmp < 0 -> lo = mid + 1
                cmp > 0 -> hi = mid - 1
                else -> return (midEntry and 0xFFL).toInt()
            }
        }
        return 0
    }

    /**
     * 结合输入框光标前已有的真实文本 [beforeCursor] 计算候选词 [word] 的上下文匹配得分。
     * 返回 0 表示无明显搭配；>= 300 表示强搭配命中。
     */
    fun scoreCandidate(beforeCursor: String, word: String): Int {
        if (packedTable.isEmpty() || beforeCursor.isBlank() || word.isEmpty() || word.length > 4) return 0
        val cjk = extractTrailingClauseCjk(beforeCursor)
        if (cjk.isEmpty()) return 0

        var best = 0

        // 1. 直接紧邻后缀匹配（最强信号：如「使出」+「全力」、「合法」+「权利」、「下午三」+「点」）
        if (cjk.length >= 3) {
            val s3 = lookupPair(cjk.substring(cjk.length - 3), word)
            if (s3 > 0) best = maxOf(best, s3 * 3 + 80)
        }
        if (cjk.length >= 2) {
            val s2 = lookupPair(cjk.substring(cjk.length - 2), word)
            if (s2 > 0) best = maxOf(best, s2 * 3 + 40)
        }
        val lastCh = cjk.last()
        if (lastCh !in WEAK_PARTICLES) {
            val s1 = lookupPair(lastCh.toString(), word)
            if (s1 >= 110) best = maxOf(best, s1 * 2)
        }

        // 2. 跨虚词桥接（如「使出了|」->「使出」、「合法的|」->「合法」）
        val stripped = cjk.trimEnd { it in BRIDGE_PARTICLES }
        if (stripped.isNotEmpty() && stripped.length < cjk.length) {
            if (stripped.length >= 3) {
                val p3 = lookupPair(stripped.substring(stripped.length - 3), word)
                if (p3 > 0) best = maxOf(best, p3 * 2 + 120)
            }
            if (stripped.length >= 2) {
                val p2 = lookupPair(stripped.substring(stripped.length - 2), word)
                if (p2 > 0) best = maxOf(best, p2 * 2 + 90)
            }
        }

        // 3. 当前短句近距离 2 字词语义桥接（如「我们要维护自己的|」中的「维护」+「权利」）
        if (word.length >= 2 && cjk.length >= 3) {
            val winStart = (cjk.length - 7).coerceAtLeast(0)
            for (i in winStart..(cjk.length - 2)) {
                val sub2 = cjk.substring(i, i + 2)
                if (sub2.any { it in WEAK_PARTICLES }) continue
                val sw = lookupPair(sub2, word)
                if (sw >= 180) {
                    best = maxOf(best, sw * 2 + 20)
                }
            }
        }

        return best
    }

    /** 提取光标前最近一个标点分句内的连续中文字符（遇到句号/逗号/换行截断，避免跨句串扰）。 */
    private fun extractTrailingClauseCjk(before: String): String {
        val sb = StringBuilder(10)
        for (i in before.length - 1 downTo 0) {
            val ch = before[i]
            if (ch in '\u4e00'..'\u9fff') {
                sb.append(ch)
                if (sb.length >= 9) break
            } else if (ch.isWhitespace()) {
                continue
            } else {
                // 遇到标点或非中文分界符即停止（同一分句内才做强搭配）
                break
            }
        }
        return sb.reverse().toString()
    }

    private fun fnv1a56(prefix: String, word: String): Long {
        var h = FNV_OFFSET
        val bytes = "$prefix\t$word".toByteArray(Charsets.UTF_8)
        for (b in bytes) {
            h = h xor (b.toLong() and 0xFFL)
            h *= FNV_PRIME
        }
        return h and KEY_MASK
    }

    companion object {
        private const val FNV_OFFSET = -0x340d631b7bdddcdbL // 0xCBF29CE484222325 unsigned
        private const val FNV_PRIME = 0x100000001b3L
        private const val KEY_MASK = -0x100L // 0xFFFFFFFFFFFFFF00 unsigned
        private val WEAK_PARTICLES = setOf('的', '地', '得', '了', '着', '过', '是', '在', '有', '和', '与')
        private val BRIDGE_PARTICLES = setOf('的', '地', '得', '了', '着', '过')
    }
}
