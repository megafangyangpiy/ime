package org.megarecharge.myime.habit

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * megaMyIME 四层本地打字习惯大脑（SQLite，本地持久化 + 支持私有云端自动备份与多端无冲突合并）。
 *
 * - L1 user_phrases   : 个人高频词与短语（统计累计次数 + 同码选择概率 P(w|code) + 45 天指数时间衰减 + 手动置顶）
 * - L2 context_bigrams: 个人前文搭配习惯（统计条件概率 P(w|prev_ctx, code)，跨词与跨气泡实时纠歧）
 * - L3 abbrev_prefs   : 个人缩写/简拼直达表（如 "bzhf" -> "保证合法"，用 2 次即锁定前排）
 * - L4 touch_offsets & typo_pairs: 拇指触控偏移 EMA 自适应校准 + 常见手滑误拼记忆
 */
class MegaHabitEngine(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    @Volatile
    var dirtyForSync: Boolean = false

    data class HabitEntry(
        val code: String,
        val word: String,
        val score: Double,
        val freq: Int,
        val pinned: Boolean,
        val source: String,
        val probPercent: Int = 100,
    )

    data class ContextHabitEntry(
        val prevCtx: String,
        val code: String,
        val word: String,
        val freq: Int,
        val probPercent: Int,
    )

    data class HabitStats(
        val phraseCount: Int,
        val contextCount: Int,
        val abbrevCount: Int,
        val typoCount: Int,
        val touchSamples: Int,
    )

    data class TouchOffset(val dx: Float, val dy: Float, val samples: Int)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_phrases (
                code TEXT NOT NULL,
                word TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 1,
                last_used INTEGER NOT NULL,
                pinned INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (code, word)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_phrases_code ON user_phrases(code)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS context_bigrams (
                prev_ctx TEXT NOT NULL,
                code TEXT NOT NULL,
                word TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 1,
                last_used INTEGER NOT NULL,
                PRIMARY KEY (prev_ctx, code, word)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ctx_lookup ON context_bigrams(prev_ctx, code)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS abbrev_prefs (
                code TEXT NOT NULL,
                word TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 1,
                last_used INTEGER NOT NULL,
                pinned INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (code, word)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_abbrev_code ON abbrev_prefs(code)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS typo_pairs (
                wrong_code TEXT NOT NULL,
                word TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 1,
                last_used INTEGER NOT NULL,
                PRIMARY KEY (wrong_code, word)
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS touch_offsets (
                key_char TEXT PRIMARY KEY,
                avg_dx REAL NOT NULL DEFAULT 0,
                avg_dy REAL NOT NULL DEFAULT 0,
                samples INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    /** 记录一次成功上屏：同步更新 L1 个人词频、L2 上下文搭配、L3 缩写直达。 */
    @Synchronized
    fun recordCommit(
        rawCode: String,
        committedWord: String,
        beforeCursor: String,
        isAbbrevCandidate: Boolean,
        previousCommitWord: String? = null,
        previousCommitCode: String? = null,
    ) {
        val code = rawCode.trim().lowercase()
        val word = committedWord.trim()
        if (code.isEmpty() || word.isEmpty() || word.length > 16) return
        val now = System.currentTimeMillis()
        val db = writableDatabase

        db.beginTransaction()
        try {
            // L1: 个人高频词与短语
            upsertFreq(db, "user_phrases", arrayOf("code", "word"), arrayOf(code, word), now)

            // L2: 跨次上屏上下文搭配（提取光标前 2 字和 4 字两个窗口，覆盖短词与四字短语）
            val cjkTail = extractCjkTail(beforeCursor, 4)
            if (cjkTail.length >= 2) {
                upsertContext(db, cjkTail, code, word, now)
                if (cjkTail.length > 2) {
                    upsertContext(db, cjkTail.takeLast(2), code, word, now)
                }
            }

            // 连续上屏组合记词：如刚上屏「保证合法」，紧接着上屏「权利」-> 自动记下「保证合法权利」及其合并简码
            if (!previousCommitWord.isNullOrBlank() && !previousCommitCode.isNullOrBlank()) {
                val combinedWord = previousCommitWord + word
                val combinedCode = (previousCommitCode + code).lowercase()
                if (combinedWord.length in 3..8 && combinedCode.length in 3..24) {
                    upsertFreq(db, "user_phrases", arrayOf("code", "word"), arrayOf(combinedCode, combinedWord), now)
                }
            }

            // L3: 缩写/简拼直达记忆（当输入长度 <= 汉字数，且多为首字母缩写时自动记录）
            val isLikelyAbbrev = isAbbrevCandidate ||
                (code.all { it in 'a'..'z' } && code.length in 2..8 && code.length <= word.length)
            if (isLikelyAbbrev) {
                upsertFreq(db, "abbrev_prefs", arrayOf("code", "word"), arrayOf(code, word), now)
            }

            db.setTransactionSuccessful()
            dirtyForSync = true
        } finally {
            db.endTransaction()
        }
    }

    /** 记录用户退格修正后的常见手滑误拼（如把 quanlr 改成 quanli 选了「权利」）。 */
    @Synchronized
    fun recordTypoCorrection(wrongCode: String, finalWord: String) {
        val wrong = wrongCode.trim().lowercase()
        val word = finalWord.trim()
        if (wrong.length !in 2..16 || word.isEmpty() || word.length > 12) return
        val now = System.currentTimeMillis()
        val db = writableDatabase
        val cur = db.rawQuery(
            "SELECT freq FROM typo_pairs WHERE wrong_code=? AND word=?",
            arrayOf(wrong, word),
        )
        val newFreq = cur.use { if (it.moveToFirst()) it.getInt(0) + 1 else 1 }
        val cv = ContentValues().apply {
            put("wrong_code", wrong)
            put("word", word)
            put("freq", newFreq)
            put("last_used", now)
        }
        db.insertWithOnConflict("typo_pairs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        dirtyForSync = true
    }

    /** L4: 记录单键相对键帽中心的真实落点比例偏移 (dx, dy in -0.5..0.5)，EMA 平滑更新。 */
    @Synchronized
    fun recordTouchOffset(keyChar: Char, normDx: Float, normDy: Float) {
        val k = keyChar.lowercaseChar().toString()
        val dx = normDx.coerceIn(-0.45f, 0.45f)
        val dy = normDy.coerceIn(-0.45f, 0.45f)
        val db = writableDatabase
        val cur = db.rawQuery("SELECT avg_dx, avg_dy, samples FROM touch_offsets WHERE key_char=?", arrayOf(k))
        var avgDx = dx
        var avgDy = dy
        var samples = 1
        cur.use {
            if (it.moveToFirst()) {
                val oldDx = it.getFloat(0)
                val oldDy = it.getFloat(1)
                val oldN = it.getInt(2)
                val alpha = if (oldN < 12) 1f / (oldN + 1) else 0.08f
                avgDx = (oldDx * (1f - alpha) + dx * alpha).coerceIn(-0.28f, 0.28f)
                avgDy = (oldDy * (1f - alpha) + dy * alpha).coerceIn(-0.28f, 0.28f)
                samples = oldN + 1
            }
        }
        val cv = ContentValues().apply {
            put("key_char", k)
            put("avg_dx", avgDx)
            put("avg_dy", avgDy)
            put("samples", samples)
        }
        db.insertWithOnConflict("touch_offsets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun loadAllTouchOffsets(): Map<Char, TouchOffset> {
        val map = HashMap<Char, TouchOffset>()
        readableDatabase.rawQuery("SELECT key_char, avg_dx, avg_dy, samples FROM touch_offsets", null).use { cur ->
            while (cur.moveToNext()) {
                val s = cur.getString(0)
                if (s.length == 1) {
                    map[s[0]] = TouchOffset(cur.getFloat(1), cur.getFloat(2), cur.getInt(3))
                }
            }
        }
        return map
    }

    /** 综合查询 L1/L2/L3/L4（结合累计次数 + 同码选择概率 P(w|code) + 45天衰减）给候选重排器提供加分。 */
    fun queryBoosts(rawCode: String, beforeCursor: String, useContext: Boolean): List<HabitEntry> {
        val code = rawCode.trim().lowercase()
        if (code.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val scores = LinkedHashMap<String, HabitEntry>()
        val db = readableDatabase

        data class RawRow(val word: String, val freq: Int, val ts: Long, val pinned: Boolean, val decayedW: Double)

        fun addCandidate(word: String, addScore: Double, freq: Int, pinned: Boolean, source: String, probPct: Int) {
            val prev = scores[word]
            if (prev == null) {
                scores[word] = HabitEntry(code, word, addScore, freq, pinned, source, probPct)
            } else {
                scores[word] = prev.copy(
                    score = prev.score + addScore,
                    freq = maxOf(prev.freq, freq),
                    pinned = prev.pinned || pinned,
                    source = if (addScore > prev.score) source else prev.source,
                    probPercent = maxOf(prev.probPercent, probPct),
                )
            }
        }

        // L2: 个人上下文条件概率 P(word | prev_ctx, code)
        if (useContext) {
            val tail4 = extractCjkTail(beforeCursor, 4)
            val ctxKeys = buildList {
                if (tail4.length >= 2) add(tail4 to 420.0)
                if (tail4.length > 2) add(tail4.takeLast(2) to 260.0)
            }
            for ((ctx, weight) in ctxKeys) {
                val rows = ArrayList<RawRow>(8)
                db.rawQuery(
                    "SELECT word, freq, last_used FROM context_bigrams WHERE prev_ctx=? AND code=? ORDER BY freq DESC LIMIT 10",
                    arrayOf(ctx, code),
                ).use { cur ->
                    while (cur.moveToNext()) {
                        val w = cur.getString(0)
                        val f = cur.getInt(1)
                        val ts = cur.getLong(2)
                        rows += RawRow(w, f, ts, false, f * decay(now, ts))
                    }
                }
                val sumW = rows.sumOf { it.decayedW }.coerceAtLeast(1e-6)
                for (r in rows) {
                    val prob = r.decayedW / sumW
                    val pct = (prob * 100.0).roundToInt().coerceIn(1, 100)
                    val sc = weight * decay(now, r.ts) * (0.65 + 0.75 * prob) * (1.0 + 0.30 * r.freq)
                    addCandidate(r.word, sc, r.freq, false, "上下文", pct)
                }
            }
        }

        // L3: 个人缩写/简拼概率 P(word | abbrev_code)
        run {
            val rows = ArrayList<RawRow>(8)
            db.rawQuery(
                "SELECT word, freq, last_used, pinned FROM abbrev_prefs WHERE code=? ORDER BY pinned DESC, freq DESC LIMIT 10",
                arrayOf(code),
            ).use { cur ->
                while (cur.moveToNext()) {
                    val w = cur.getString(0)
                    val f = cur.getInt(1)
                    val ts = cur.getLong(2)
                    val pin = cur.getInt(3) == 1
                    rows += RawRow(w, f, ts, pin, f * decay(now, ts))
                }
            }
            val sumW = rows.sumOf { it.decayedW }.coerceAtLeast(1e-6)
            for (r in rows) {
                val prob = r.decayedW / sumW
                val pct = (prob * 100.0).roundToInt().coerceIn(1, 100)
                val base = if (r.pinned) 900.0 else if (r.freq >= 2) 185.0 + 90.0 * prob else 85.0 + 45.0 * prob
                addCandidate(r.word, base * decay(now, r.ts) * (1.0 + 0.25 * r.freq), r.freq, r.pinned, "简拼记忆", pct)
            }
        }

        // L1: 个人高频词次数 + 同码概率 P(word | code) + 45 天时间衰减
        run {
            val rows = ArrayList<RawRow>(12)
            db.rawQuery(
                "SELECT word, freq, last_used, pinned FROM user_phrases WHERE code=? ORDER BY pinned DESC, freq DESC LIMIT 12",
                arrayOf(code),
            ).use { cur ->
                while (cur.moveToNext()) {
                    val w = cur.getString(0)
                    val f = cur.getInt(1)
                    val ts = cur.getLong(2)
                    val pin = cur.getInt(3) == 1
                    rows += RawRow(w, f, ts, pin, f * decay(now, ts))
                }
            }
            val sumW = rows.sumOf { it.decayedW }.coerceAtLeast(1e-6)
            for (r in rows) {
                val prob = r.decayedW / sumW
                val pct = (prob * 100.0).roundToInt().coerceIn(1, 100)
                val base = if (r.pinned) 950.0 else 65.0 + 95.0 * prob
                addCandidate(r.word, base * decay(now, r.ts) * (1.0 + 0.28 * r.freq), r.freq, r.pinned, "习惯词", pct)
            }
        }

        // L4: 常见手滑误拼纠错直达
        db.rawQuery(
            "SELECT word, freq, last_used FROM typo_pairs WHERE wrong_code=? ORDER BY freq DESC LIMIT 4",
            arrayOf(code),
        ).use { cur ->
            while (cur.moveToNext()) {
                val w = cur.getString(0)
                val f = cur.getInt(1)
                val ts = cur.getLong(2)
                addCandidate(w, 160.0 * decay(now, ts) * (1.0 + 0.3 * f), f, false, "纠错记忆", 100)
            }
        }

        return scores.values.sortedByDescending { it.score }
    }

    /** 手动添加或置顶个人词条（支持全拼、简拼或九键数字编码）。 */
    @Synchronized
    fun addCustomWord(rawCode: String, rawWord: String, pin: Boolean = true): Boolean {
        val code = rawCode.trim().lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
        val word = rawWord.trim()
        if (code.isEmpty() || word.isEmpty()) return false
        val now = System.currentTimeMillis()
        val db = writableDatabase
        val oldFreq = db.rawQuery(
            "SELECT freq FROM user_phrases WHERE code=? AND word=?",
            arrayOf(code, word),
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val cv = ContentValues().apply {
            put("code", code)
            put("word", word)
            put("freq", maxOf(oldFreq + 1, if (pin) 10 else 3))
            put("last_used", now)
            put("pinned", if (pin) 1 else 0)
        }
        db.insertWithOnConflict("user_phrases", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        if (code.length <= word.length) {
            db.insertWithOnConflict("abbrev_prefs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
        dirtyForSync = true
        return true
    }

    /** 长按候选词「置顶」 */
    @Synchronized
    fun pinWord(rawCode: String, word: String) {
        addCustomWord(rawCode, word, pin = true)
    }

    /** 长按候选词「遗忘 / 删除」，防止错词污染习惯库 */
    @Synchronized
    fun forgetWord(word: String) {
        val w = word.trim()
        if (w.isEmpty()) return
        val db = writableDatabase
        db.delete("user_phrases", "word=?", arrayOf(w))
        db.delete("context_bigrams", "word=?", arrayOf(w))
        db.delete("abbrev_prefs", "word=?", arrayOf(w))
        db.delete("typo_pairs", "word=?", arrayOf(w))
        dirtyForSync = true
    }

    @Synchronized
    fun forgetContextHabit(prevCtx: String, code: String, word: String) {
        writableDatabase.delete(
            "context_bigrams",
            "prev_ctx=? AND code=? AND word=?",
            arrayOf(prevCtx, code, word),
        )
        dirtyForSync = true
    }

    @Synchronized
    fun clearAllHabits() {
        val db = writableDatabase
        db.delete("user_phrases", null, null)
        db.delete("context_bigrams", null, null)
        db.delete("abbrev_prefs", null, null)
        db.delete("typo_pairs", null, null)
        db.delete("touch_offsets", null, null)
        dirtyForSync = true
    }

    /** 仅返回用户手动添加或长按置顶的自定义词条（界面展示清爽干净，不混入自动学习的日常流水词）。 */
    fun getPinnedCustomWords(limit: Int = 100): List<HabitEntry> {
        val list = mutableListOf<HabitEntry>()
        readableDatabase.rawQuery(
            "SELECT code, word, freq, last_used FROM user_phrases WHERE pinned = 1 ORDER BY last_used DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cur ->
            while (cur.moveToNext()) {
                list += HabitEntry(
                    code = cur.getString(0),
                    word = cur.getString(1),
                    score = cur.getInt(2).toDouble(),
                    freq = cur.getInt(2),
                    pinned = true,
                    source = "自定义",
                    probPercent = 100,
                )
            }
        }
        return list
    }

    fun getTopLearnedPhrases(limit: Int = 40): List<HabitEntry> {
        val list = mutableListOf<HabitEntry>()
        val now = System.currentTimeMillis()
        readableDatabase.rawQuery(
            """
            SELECT u.code, u.word, u.freq, u.pinned, u.last_used,
                   (SELECT COALESCE(SUM(u2.freq), 1) FROM user_phrases u2 WHERE u2.code = u.code) AS total_f
            FROM user_phrases u
            ORDER BY u.pinned DESC, u.freq DESC, u.last_used DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { cur ->
            while (cur.moveToNext()) {
                val c = cur.getString(0)
                val w = cur.getString(1)
                val f = cur.getInt(2)
                val pin = cur.getInt(3) == 1
                val ts = cur.getLong(4)
                val totalF = cur.getInt(5).coerceAtLeast(1)
                val pct = ((f * 100.0) / totalF).roundToInt().coerceIn(1, 100)
                list += HabitEntry(c, w, f * decay(now, ts), f, pin, "词频", pct)
            }
        }
        return list
    }

    fun getTopContextHabits(limit: Int = 30): List<ContextHabitEntry> {
        val list = mutableListOf<ContextHabitEntry>()
        readableDatabase.rawQuery(
            """
            SELECT b.prev_ctx, b.code, b.word, b.freq,
                   (SELECT COALESCE(SUM(b2.freq), 1) FROM context_bigrams b2 WHERE b2.prev_ctx = b.prev_ctx AND b2.code = b.code) AS total_f
            FROM context_bigrams b
            ORDER BY b.freq DESC, b.last_used DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { cur ->
            while (cur.moveToNext()) {
                val ctx = cur.getString(0)
                val c = cur.getString(1)
                val w = cur.getString(2)
                val f = cur.getInt(3)
                val totalF = cur.getInt(4).coerceAtLeast(1)
                val pct = ((f * 100.0) / totalF).roundToInt().coerceIn(1, 100)
                list += ContextHabitEntry(ctx, c, w, f, pct)
            }
        }
        return list
    }

    fun getStats(): HabitStats {
        fun count(table: String): Int =
            readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val touchSamples =
            readableDatabase.rawQuery("SELECT COALESCE(SUM(samples), 0) FROM touch_offsets", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        return HabitStats(
            phraseCount = count("user_phrases"),
            contextCount = count("context_bigrams"),
            abbrevCount = count("abbrev_prefs"),
            typoCount = count("typo_pairs"),
            touchSamples = touchSamples,
        )
    }

    /** 导出全量四层习惯 JSON 快照（含次数、概率基础计数、上下文、简拼、纠错与触控热区）用于私有云端同步 */
    fun exportSnapshotJson(): String {
        val root = JSONObject()
        val phrases = JSONArray()
        readableDatabase.rawQuery("SELECT code, word, freq, last_used, pinned FROM user_phrases LIMIT 8000", null).use { c ->
            while (c.moveToNext()) {
                phrases.put(JSONObject().apply {
                    put("c", c.getString(0)); put("w", c.getString(1)); put("f", c.getInt(2))
                    put("t", c.getLong(3)); put("p", c.getInt(4))
                })
            }
        }
        val bigrams = JSONArray()
        readableDatabase.rawQuery("SELECT prev_ctx, code, word, freq, last_used FROM context_bigrams LIMIT 8000", null).use { c ->
            while (c.moveToNext()) {
                bigrams.put(JSONObject().apply {
                    put("x", c.getString(0)); put("c", c.getString(1)); put("w", c.getString(2))
                    put("f", c.getInt(3)); put("t", c.getLong(4))
                })
            }
        }
        val abbrevs = JSONArray()
        readableDatabase.rawQuery("SELECT code, word, freq, last_used, pinned FROM abbrev_prefs LIMIT 5000", null).use { c ->
            while (c.moveToNext()) {
                abbrevs.put(JSONObject().apply {
                    put("c", c.getString(0)); put("w", c.getString(1)); put("f", c.getInt(2))
                    put("t", c.getLong(3)); put("p", c.getInt(4))
                })
            }
        }
        val typos = JSONArray()
        readableDatabase.rawQuery("SELECT wrong_code, word, freq, last_used FROM typo_pairs LIMIT 3000", null).use { c ->
            while (c.moveToNext()) {
                typos.put(JSONObject().apply {
                    put("c", c.getString(0)); put("w", c.getString(1))
                    put("f", c.getInt(2)); put("t", c.getLong(3))
                })
            }
        }
        val touches = JSONArray()
        readableDatabase.rawQuery("SELECT key_char, avg_dx, avg_dy, samples FROM touch_offsets", null).use { c ->
            while (c.moveToNext()) {
                touches.put(JSONObject().apply {
                    put("k", c.getString(0)); put("dx", c.getDouble(1))
                    put("dy", c.getDouble(2)); put("n", c.getInt(3))
                })
            }
        }
        root.put("version", 2)
        root.put("phrases", phrases)
        root.put("bigrams", bigrams)
        root.put("abbrevs", abbrevs)
        root.put("typos", typos)
        root.put("touches", touches)
        return root.toString()
    }

    /** 无冲突合并来自云端/另一台设备的习惯快照（取较大次数与最新时间） */
    @Synchronized
    fun mergeSnapshotJson(jsonText: String) {
        val root = JSONObject(jsonText)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val phrases = root.optJSONArray("phrases")
            if (phrases != null) {
                for (i in 0 until phrases.length()) {
                    val o = phrases.getJSONObject(i)
                    mergeTableRow(db, "user_phrases", o.getString("c"), o.getString("w"), o.getInt("f"), o.getLong("t"), o.optInt("p", 0))
                }
            }
            val abbrevs = root.optJSONArray("abbrevs")
            if (abbrevs != null) {
                for (i in 0 until abbrevs.length()) {
                    val o = abbrevs.getJSONObject(i)
                    mergeTableRow(db, "abbrev_prefs", o.getString("c"), o.getString("w"), o.getInt("f"), o.getLong("t"), o.optInt("p", 0))
                }
            }
            val bigrams = root.optJSONArray("bigrams")
            if (bigrams != null) {
                for (i in 0 until bigrams.length()) {
                    val o = bigrams.getJSONObject(i)
                    val x = o.getString("x"); val c = o.getString("c"); val w = o.getString("w")
                    val f = o.getInt("f"); val t = o.getLong("t")
                    val cur = db.rawQuery("SELECT freq, last_used FROM context_bigrams WHERE prev_ctx=? AND code=? AND word=?", arrayOf(x, c, w))
                    var nf = f; var nt = t
                    cur.use {
                        if (it.moveToFirst()) {
                            nf = maxOf(f, it.getInt(0))
                            nt = maxOf(t, it.getLong(1))
                        }
                    }
                    val cv = ContentValues().apply {
                        put("prev_ctx", x); put("code", c); put("word", w); put("freq", nf); put("last_used", nt)
                    }
                    db.insertWithOnConflict("context_bigrams", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            val typos = root.optJSONArray("typos")
            if (typos != null) {
                for (i in 0 until typos.length()) {
                    val o = typos.getJSONObject(i)
                    val c = o.getString("c"); val w = o.getString("w")
                    val f = o.getInt("f"); val t = o.getLong("t")
                    val cur = db.rawQuery("SELECT freq, last_used FROM typo_pairs WHERE wrong_code=? AND word=?", arrayOf(c, w))
                    var nf = f; var nt = t
                    cur.use {
                        if (it.moveToFirst()) {
                            nf = maxOf(f, it.getInt(0))
                            nt = maxOf(t, it.getLong(1))
                        }
                    }
                    val cv = ContentValues().apply {
                        put("wrong_code", c); put("word", w); put("freq", nf); put("last_used", nt)
                    }
                    db.insertWithOnConflict("typo_pairs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun mergeTableRow(db: SQLiteDatabase, table: String, code: String, word: String, freq: Int, ts: Long, pinned: Int) {
        val cur = db.rawQuery("SELECT freq, last_used, pinned FROM $table WHERE code=? AND word=?", arrayOf(code, word))
        var nf = freq; var nt = ts; var np = pinned
        cur.use {
            if (it.moveToFirst()) {
                nf = maxOf(freq, it.getInt(0))
                nt = maxOf(ts, it.getLong(1))
                np = maxOf(pinned, it.getInt(2))
            }
        }
        val cv = ContentValues().apply {
            put("code", code); put("word", word); put("freq", nf); put("last_used", nt); put("pinned", np)
        }
        db.insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun upsertFreq(db: SQLiteDatabase, table: String, keys: Array<String>, vals: Array<String>, now: Long) {
        val cur = db.rawQuery("SELECT freq, pinned FROM $table WHERE ${keys[0]}=? AND ${keys[1]}=?", vals)
        var freq = 1
        var pinned = 0
        cur.use {
            if (it.moveToFirst()) {
                freq = it.getInt(0) + 1
                pinned = it.getInt(1)
            }
        }
        val cv = ContentValues().apply {
            put(keys[0], vals[0]); put(keys[1], vals[1]); put("freq", freq); put("last_used", now); put("pinned", pinned)
        }
        db.insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun upsertContext(db: SQLiteDatabase, prevCtx: String, code: String, word: String, now: Long) {
        val cur = db.rawQuery(
            "SELECT freq FROM context_bigrams WHERE prev_ctx=? AND code=? AND word=?",
            arrayOf(prevCtx, code, word),
        )
        val freq = cur.use { if (it.moveToFirst()) it.getInt(0) + 1 else 1 }
        val cv = ContentValues().apply {
            put("prev_ctx", prevCtx); put("code", code); put("word", word); put("freq", freq); put("last_used", now)
        }
        db.insertWithOnConflict("context_bigrams", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun decay(nowMs: Long, lastUsedMs: Long): Double {
        val days = ((nowMs - lastUsedMs).coerceAtLeast(0L)) / 86_400_000.0
        return exp(-days / 45.0)
    }

    private fun extractCjkTail(text: String, maxLen: Int): String {
        val sb = StringBuilder()
        for (i in text.length - 1 downTo 0) {
            val ch = text[i]
            if (ch in '\u4e00'..'\u9fff') {
                sb.append(ch)
                if (sb.length >= maxLen) break
            } else if (sb.isNotEmpty()) {
                break
            }
        }
        return sb.reverse().toString()
    }

    companion object {
        private const val DB_NAME = "megamyime_habits.db"
        private const val DB_VERSION = 1
    }
}
