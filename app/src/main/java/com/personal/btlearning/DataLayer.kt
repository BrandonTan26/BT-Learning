package com.personal.btlearning

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream
import kotlin.math.max

data class QaEntry(
    val id: Long = 0,
    val sourceFile: String,
    val question: String,
    val answer: String,
    val normQuestion: String = TextMatcher.normalize(question)
)

data class ModuleSummary(val sourceFile: String, val count: Int)
data class NikAccount(val id: Long = 0, val nik: String, val password: String)

data class QuizHistoryEntry(
    val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val questionNo: String,
    val question: String,
    val selectedAnswer: String,
    val sourceType: String,
    val confidence: Int
)

data class ExtractedQuizQuestion(
    val domId: String,
    val numberText: String,
    val questionText: String,
    val options: List<ExtractedQuizOption>
)

data class ExtractedQuizOption(val inputId: String, val labelText: String, val isChecked: Boolean)

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("btlearning_prefs_v2", Context.MODE_PRIVATE)

    var autoPilotEnabled: Boolean
        get() = prefs.getBoolean("auto_pilot", true)
        set(v) = prefs.edit().putBoolean("auto_pilot", v).apply()

    var aiCorrectionEnabled: Boolean
        get() = prefs.getBoolean("ai_correction", true)
        set(v) = prefs.edit().putBoolean("ai_correction", v).apply()

    var finishAlarmEnabled: Boolean
        get() = prefs.getBoolean("finish_alarm", true)
        set(v) = prefs.edit().putBoolean("finish_alarm", v).apply()

    var bgmEnabled: Boolean
        get() = prefs.getBoolean("bgm_enabled", true)
        set(v) = prefs.edit().putBoolean("bgm_enabled", v).apply()

    var geminiApiKey: String
        get() {
            val saved = prefs.getString("gemini_api_key", "") ?: ""
            return if (saved.isNotBlank()) saved else BuildConfig.DEFAULT_GEMINI_KEY
        }
        set(v) = prefs.edit().putString("gemini_api_key", v.trim()).apply()

    var geminiActiveModel: String
        get() = prefs.getString("gemini_model", "") ?: ""
        set(v) = prefs.edit().putString("gemini_model", v).apply()

    var lastUrl: String
        get() = prefs.getString("last_url", "https://alfalearning.sat.co.id/") ?: "https://alfalearning.sat.co.id/"
        set(v) = prefs.edit().putString("last_url", v).apply()

    var importedBuiltInFiles: Set<String>
        get() = prefs.getStringSet("imported_builtin_files", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("imported_builtin_files", v).apply()

    var syncedGithubFiles: Set<String>
        get() = prefs.getStringSet("synced_github_files", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("synced_github_files", v).apply()

    var installedDbVersion: String
        get() = prefs.getString("installed_db_version", "") ?: ""
        set(v) = prefs.edit().putString("installed_db_version", v).apply()
}

class BgmManager(private val context: Context) {
    private var mediaPlayer: MediaPlayer? = null

    fun startIfEnabled(enabled: Boolean) {
        if (!enabled) {
            stop()
            return
        }
        if (mediaPlayer?.isPlaying == true) return
        try {
            val afd = context.assets.openFd("bgm.mp3")
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = true
                setVolume(0.40f, 0.40f)
                prepare()
                start()
            }
        } catch (_: Exception) {}
    }

    fun pause() {
        try {
            if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause()
        } catch (_: Exception) {}
    }

    fun stop() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }
}

object TextMatcher {
    private val nonAlphaNum = Regex("[^a-z0-9\\s]")
    private val multiSpace = Regex("\\s+")
    private val optionPrefix = Regex("^(?:[a-e]|\\d{1,2})\\s*[.)\\-:]\\s*", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    val stopWords = setOf(
        "yang", "dan", "di", "ke", "dari", "untuk", "dengan", "pada", "dalam", "adalah",
        "itu", "ini", "tidak", "akan", "atau", "sebagai", "berikut", "dibawah", "diatas",
        "merupakan", "sebuah", "dapat", "harus", "oleh", "karena", "jika", "maka", "agar",
        "yaitu", "seperti", "antara", "tersebut", "secara", "semua", "setiap", "suatu",
        "telah", "bisa", "saat", "bila", "namun", "tetapi", "ketika", "tentang", "apa",
        "apakah", "manakah", "bagaimana", "berapakah", "siapakah", "dimanakah", "mana",
        "termasuk", "kecuali", "bawah", "atas", "soal", "pertanyaan"
    )

    fun normalize(text: String): String =
        text.lowercase().replace('\n', ' ').replace('\r', ' ').replace(nonAlphaNum, " ").replace(multiSpace, " ").trim()

    fun stripOptionPrefix(text: String): String =
        text.trim().replace(optionPrefix, "").trim()

    fun tokenize(normText: String, removeStopWords: Boolean = false): Set<String> {
        if (normText.isBlank()) return emptySet()
        return normText.split(" ").filter { tok ->
            val okLen = tok.length >= 2 || tok.all { it.isDigit() }
            okLen && (!removeStopWords || tok !in stopWords)
        }.toSet()
    }

    private fun bigrams(s: String): Set<String> {
        if (s.length < 2) return setOf(s)
        val out = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
        return out
    }

    fun similarity(a: String, b: String, ignoreStopWords: Boolean = false): Double {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0

        if (na.contains(nb) || nb.contains(na)) {
            val minLen = minOf(na.length, nb.length).toDouble()
            val maxLen = max(na.length, nb.length).toDouble()
            val ratio = minLen / maxLen
            if (minLen >= 3.0 && ratio >= 0.35) return (0.86 + (ratio * 0.13)).coerceAtMost(0.99)
            if (minLen >= 4.0) return (0.74 + (ratio * 0.18)).coerceAtMost(0.92)
        }

        val setA = tokenize(na, ignoreStopWords)
        val setB = tokenize(nb, ignoreStopWords)
        val wordScore = if (setA.isNotEmpty() && setB.isNotEmpty()) {
            val inter = setA.intersect(setB).size.toDouble()
            val union = setA.union(setB).size.toDouble()
            (inter / union) * 0.45 + (inter / minOf(setA.size, setB.size).toDouble()) * 0.55
        } else 0.0

        val bgA = bigrams(na)
        val bgB = bigrams(nb)
        val bgInter = bgA.intersect(bgB).size.toDouble()
        val dice = (2.0 * bgInter) / (bgA.size + bgB.size).toDouble()

        return (wordScore * 0.70) + (dice * 0.30)
    }

    data class MatchResult(
        val option: ExtractedQuizOption,
        val confidence: Int,
        val questionScore: Int,
        val answerScore: Int,
        val matchedEntry: QaEntry
    )

    fun findBestOptionMatch(question: ExtractedQuizQuestion, candidates: List<QaEntry>): MatchResult? {
        var best: MatchResult? = null
        var bestScore = 0.0
        val qNorm = normalize(question.questionText)
        val cleanOpts = question.options.map { it to stripOptionPrefix(it.labelText) }

        for (c in candidates) {
            val qScore = similarity(qNorm, c.normQuestion, ignoreStopWords = true)
            if (qScore < 0.35) continue

            val cleanAns = stripOptionPrefix(c.answer)
            if (cleanAns.isEmpty()) continue

            var bestOptForEntry: ExtractedQuizOption? = null
            var bestOptScore = 0.0
            for ((opt, cleanOpt) in cleanOpts) {
                val aScore = similarity(cleanOpt, cleanAns, ignoreStopWords = false)
                if (aScore > bestOptScore) {
                    bestOptScore = aScore
                    bestOptForEntry = opt
                }
            }
            if (bestOptForEntry == null) continue

            val minAnsThresh = when {
                qScore >= 0.80 -> 0.25
                qScore >= 0.65 -> 0.32
                else -> 0.45
            }
            if (bestOptScore < minAnsThresh) continue

            val combined = (qScore * 0.58) + (bestOptScore * 0.42)
            if (combined > bestScore) {
                bestScore = combined
                best = MatchResult(
                    option = bestOptForEntry,
                    confidence = (combined * 100).toInt().coerceIn(0, 100),
                    questionScore = (qScore * 100).toInt().coerceIn(0, 100),
                    answerScore = (bestOptScore * 100).toInt().coerceIn(0, 100),
                    matchedEntry = c
                )
            }
        }
        return if (best != null && (bestScore >= 0.48 || (best.questionScore >= 72 && best.answerScore >= 25))) best else null
    }
}

class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, "btlearning_v2.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS qa_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, source_file TEXT NOT NULL, question TEXT NOT NULL, answer TEXT NOT NULL, norm_question TEXT NOT NULL)")
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS qa_fts USING fts4(content='qa_entries', norm_question, answer)")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS qa_ai AFTER INSERT ON qa_entries BEGIN INSERT INTO qa_fts(docid, norm_question, answer) VALUES (new.id, new.norm_question, new.answer); END;")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS qa_ad AFTER DELETE ON qa_entries BEGIN DELETE FROM qa_fts WHERE docid = old.id; END;")
        db.execSQL("CREATE TABLE IF NOT EXISTS nik_accounts (id INTEGER PRIMARY KEY AUTOINCREMENT, nik TEXT NOT NULL UNIQUE, password TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS quiz_history (id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp INTEGER NOT NULL, question_no TEXT NOT NULL DEFAULT '', question TEXT NOT NULL, selected_answer TEXT NOT NULL, source_type TEXT NOT NULL, confidence INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_qa_source ON qa_entries(source_file)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_qa_norm ON qa_entries(norm_question)")
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            try {
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_qa_norm ON qa_entries(norm_question)")
            } catch (_: Exception) {}
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun getQaCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM qa_entries", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun getModuleCount(): Int = readableDatabase.rawQuery("SELECT COUNT(DISTINCT source_file) FROM qa_entries", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun getModuleSummaries(): List<ModuleSummary> {
        val list = mutableListOf<ModuleSummary>()
        readableDatabase.rawQuery("SELECT source_file, COUNT(*) FROM qa_entries GROUP BY source_file ORDER BY source_file ASC", null).use { c ->
            while (c.moveToNext()) list.add(ModuleSummary(c.getString(0), c.getInt(1)))
        }
        return list
    }

    fun getQaByModule(sourceFile: String, query: String = "", limit: Int = 120): List<QaEntry> {
        val list = mutableListOf<QaEntry>()
        val clean = TextMatcher.normalize(query)
        val cursor = if (clean.isBlank()) {
            readableDatabase.rawQuery(
                "SELECT id, source_file, question, answer, norm_question FROM qa_entries WHERE source_file = ? ORDER BY id DESC LIMIT ?",
                arrayOf(sourceFile, limit.toString())
            )
        } else {
            readableDatabase.rawQuery(
                "SELECT id, source_file, question, answer, norm_question FROM qa_entries WHERE source_file = ? AND (norm_question LIKE ? OR answer LIKE ?) LIMIT ?",
                arrayOf(sourceFile, "%$clean%", "%$clean%", limit.toString())
            )
        }
        cursor.use { c ->
            while (c.moveToNext()) list.add(QaEntry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
        }
        return list
    }

    fun deleteModule(sourceFile: String) {
        writableDatabase.delete("qa_entries", "source_file = ?", arrayOf(sourceFile))
    }

    fun isModuleExists(sourceFile: String): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM qa_entries WHERE LOWER(source_file) = LOWER(?) LIMIT 1",
        arrayOf(sourceFile.trim())
    ).use { it.moveToFirst() }

    fun getHistoryCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM quiz_history", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun insertQaBatch(entries: List<QaEntry>): Int {
        if (entries.isEmpty()) return 0
        val db = writableDatabase
        var inserted = 0
        db.beginTransaction()
        try {
            val stmt = db.compileStatement("INSERT INTO qa_entries (source_file, question, answer, norm_question) VALUES (?, ?, ?, ?)")
            for (item in entries) {
                if (item.question.isBlank() || item.answer.isBlank()) continue
                stmt.clearBindings()
                stmt.bindString(1, item.sourceFile)
                stmt.bindString(2, item.question.trim())
                stmt.bindString(3, item.answer.trim())
                stmt.bindString(4, TextMatcher.normalize(item.question))
                stmt.executeInsert()
                inserted++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return inserted
    }

    fun mergeRemoteDatabase(remoteDbFile: File, oldBuiltInModules: Set<String>): Pair<Int, Set<String>> {
        val db = writableDatabase
        val remoteModules = mutableSetOf<String>()
        var remoteCount = 0
        var attached = false
        try {
            db.execSQL("ATTACH DATABASE ? AS remote_db", arrayOf(remoteDbFile.absolutePath))
            attached = true

            db.rawQuery("SELECT DISTINCT source_file FROM remote_db.qa_entries", null).use { c ->
                while (c.moveToNext()) {
                    val m = c.getString(0)?.trim()
                    if (!m.isNullOrEmpty()) remoteModules.add(m)
                }
            }
            db.rawQuery("SELECT COUNT(*) FROM remote_db.qa_entries", null).use { c ->
                if (c.moveToFirst()) remoteCount = c.getInt(0)
            }

            db.beginTransaction()
            try {
                // Hapus hanya modul bawaan GitHub lama; NIK, Riwayat, dan modul upload manual HP tetap aman
                val toReplace = oldBuiltInModules + remoteModules
                for (mod in toReplace) {
                    db.delete("qa_entries", "source_file = ?", arrayOf(mod))
                }
                db.execSQL(
                    "INSERT INTO qa_entries (source_file, question, answer, norm_question) " +
                        "SELECT source_file, question, answer, norm_question FROM remote_db.qa_entries"
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            if (attached) {
                try { db.execSQL("DETACH DATABASE remote_db") } catch (_: Exception) {}
            }
        }
        return Pair(remoteCount, remoteModules)
    }

    fun deleteQaById(id: Long) { writableDatabase.delete("qa_entries", "id = ?", arrayOf(id.toString())) }

    fun clearAllQa() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("qa_entries", null, null)
            db.execSQL("DELETE FROM qa_fts")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // MESIN PENCARI 3 LAPIS ANTI-KETIMBUN (seluruh 90+ modul dibaca sama rata)
    fun findTopCandidatesForQuestion(questionText: String): List<QaEntry> {
        val norm = TextMatcher.normalize(questionText)
        if (norm.isBlank()) return emptyList()

        val seenIds = HashSet<Long>()
        val results = mutableListOf<QaEntry>()

        // LAPIS 1: Exact & Prefix Index Match (< 5ms di seluruh modul dari ke-1 s/d ke-90+)
        try {
            readableDatabase.rawQuery(
                "SELECT id, source_file, question, answer, norm_question FROM qa_entries WHERE norm_question = ? LIMIT 25",
                arrayOf(norm)
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (seenIds.add(id)) results.add(QaEntry(id, c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
                }
            }
            if (results.size < 10 && norm.length >= 24) {
                val prefix = norm.take(36)
                readableDatabase.rawQuery(
                    "SELECT id, source_file, question, answer, norm_question FROM qa_entries WHERE norm_question LIKE ? LIMIT 30",
                    arrayOf("$prefix%")
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        if (seenIds.add(id)) results.add(QaEntry(id, c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
                    }
                }
            }
        } catch (_: Exception) {}

        val contentTokens = norm.split(" ")
            .filter { it.length >= 3 && it !in TextMatcher.stopWords }
            .distinct()
            .sortedByDescending { it.length }
        val fallbackTokens = norm.split(" ").filter { it.length >= 3 }.distinct().sortedByDescending { it.length }
        val tokens = if (contentTokens.size >= 2) contentTokens else fallbackTokens
        if (tokens.isEmpty()) return results

        // LAPIS 2: FTS4 Multi-Token Anti-Ketimbun (tanpa bias ORDER BY id DESC agar modul lama seperti SMKI tidak pernah kalah)
        fun runFts(query: String, limit: Int) {
            try {
                readableDatabase.rawQuery(
                    "SELECT e.id, e.source_file, e.question, e.answer, e.norm_question FROM qa_entries e JOIN qa_fts f ON e.id = f.docid WHERE qa_fts MATCH ? LIMIT ?",
                    arrayOf(query, limit.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        if (seenIds.add(id)) results.add(QaEntry(id, c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
                    }
                }
            } catch (_: Exception) {}
        }

        if (tokens.size >= 4) runFts(tokens.take(4).joinToString(" AND ") { "$it*" }, 120)
        if (results.size < 30 && tokens.size >= 3) runFts(tokens.take(3).joinToString(" AND ") { "$it*" }, 120)
        if (results.size < 30 && tokens.size >= 2) runFts("${tokens[0]}* AND ${tokens[1]}*", 120)
        if (results.size < 30 && tokens.size >= 3) runFts("${tokens[0]}* AND ${tokens[2]}*", 100)
        if (results.size < 30 && tokens.size >= 3) runFts("${tokens[1]}* AND ${tokens[2]}*", 100)
        if (results.size < 30 && tokens.size >= 4) runFts("${tokens[2]}* AND ${tokens[3]}*", 100)
        if (results.size < 80) runFts(tokens.take(6).joinToString(" OR ") { "$it*" }, 220)

        return results
    }

    fun upsertNik(nik: String, password: String) {
        val cv = ContentValues().apply { put("nik", nik.trim()); put("password", password) }
        writableDatabase.insertWithOnConflict("nik_accounts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteNik(id: Long) { writableDatabase.delete("nik_accounts", "id = ?", arrayOf(id.toString())) }

    fun getAllNiks(): List<NikAccount> {
        val list = mutableListOf<NikAccount>()
        readableDatabase.rawQuery("SELECT id, nik, password FROM nik_accounts ORDER BY id ASC", null).use { c ->
            while (c.moveToNext()) list.add(NikAccount(c.getLong(0), c.getString(1), c.getString(2)))
        }
        return list
    }

    fun addHistory(entry: QuizHistoryEntry) {
        val cv = ContentValues().apply {
            put("timestamp", entry.timestamp)
            put("question_no", entry.questionNo)
            put("question", entry.question)
            put("selected_answer", entry.selectedAnswer)
            put("source_type", entry.sourceType)
            put("confidence", entry.confidence)
        }
        val res = writableDatabase.insert("quiz_history", null, cv)
        if (res == -1L) {
            try { writableDatabase.execSQL("ALTER TABLE quiz_history ADD COLUMN question_no TEXT NOT NULL DEFAULT ''") } catch (_: Exception) {}
            writableDatabase.insert("quiz_history", null, cv)
        }
    }

    fun getRecentHistory(limit: Int = 100): List<QuizHistoryEntry> {
        val list = mutableListOf<QuizHistoryEntry>()
        try {
            readableDatabase.rawQuery("SELECT id, timestamp, question_no, question, selected_answer, source_type, confidence FROM quiz_history ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
                while (c.moveToNext()) list.add(QuizHistoryEntry(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6)))
            }
        } catch (_: Exception) {
            readableDatabase.rawQuery("SELECT id, timestamp, question, selected_answer, source_type, confidence FROM quiz_history ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
                while (c.moveToNext()) list.add(QuizHistoryEntry(c.getLong(0), c.getLong(1), "", c.getString(2), c.getString(3), c.getString(4), c.getInt(5)))
            }
        }
        return list
    }

    fun clearHistory() { writableDatabase.delete("quiz_history", null, null) }
}

object StreamingFileParser {

    fun getFileName(context: Context, uri: Uri): String {
        var name = "materi_upload"
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        return name
    }

    fun parseAndStore(context: Context, uri: Uri, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val fileName = getFileName(context, uri)
        return parseFromProvider(context, fileName, { context.contentResolver.openInputStream(uri) }, db, onProgress)
    }

    fun parseFromFile(context: Context, file: File, displayName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        return parseFromProvider(context, displayName, { FileInputStream(file) }, db, onProgress)
    }

    private fun parseFromProvider(
        context: Context,
        fileName: String,
        openStream: () -> InputStream?,
        db: DatabaseHelper,
        onProgress: (String) -> Unit
    ): Int {
        val lower = fileName.lowercase()
        onProgress("Membaca $fileName...")
        return when {
            lower.endsWith(".xlsx") -> parseXlsx(openStream, fileName, db, onProgress)
            lower.endsWith(".csv") -> parseCsv(openStream, fileName, db, onProgress)
            lower.endsWith(".json") -> parseJson(openStream, fileName, db, onProgress)
            lower.endsWith(".pdf") -> parsePdf(context, openStream, fileName, db, onProgress)
            else -> parseText(openStream, fileName, db, onProgress)
        }
    }

    private fun colRefToIndex(ref: String?): Int {
        if (ref.isNullOrBlank()) return -1
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') col = col * 26 + (ch - 'A' + 1)
            else if (ch in 'a'..'z') col = col * 26 + (ch - 'a' + 1)
            else break
        }
        return col - 1
    }

    private class ColumnMapping {
        var qIdx = -1
        var aIdx = -1
        val optIdx = mutableMapOf<String, Int>()

        fun detectHeader(row: Map<Int, String>): Boolean {
            var foundQ = -1
            var foundA = -1
            var foundStrictKey = -1
            val foundOpts = mutableMapOf<String, Int>()
            for ((idx, raw) in row) {
                val t = raw.lowercase().trim().replace(Regex("\\s+"), " ")
                if (t.isEmpty()) continue
                when {
                    t in listOf("a", "a.", "opsi a", "pilihan a", "option a", "jawaban a") -> foundOpts["a"] = idx
                    t in listOf("b", "b.", "opsi b", "pilihan b", "option b", "jawaban b") -> foundOpts["b"] = idx
                    t in listOf("c", "c.", "opsi c", "pilihan c", "option c", "jawaban c") -> foundOpts["c"] = idx
                    t in listOf("d", "d.", "opsi d", "pilihan d", "option d", "jawaban d") -> foundOpts["d"] = idx
                    t in listOf("e", "e.", "opsi e", "pilihan e", "option e", "jawaban e") -> foundOpts["e"] = idx
                    t.contains("kunci") || t == "jawaban benar" || t == "correct answer" -> foundStrictKey = idx
                    t == "jawaban" || t == "answer" || t == "jwb" || t.contains("jawaban") -> if (foundA == -1) foundA = idx
                    t == "soal" || t == "pertanyaan" || t == "question" || t.contains("pertanyaan") || t.contains("soal") -> if (foundQ == -1) foundQ = idx
                }
            }
            val finalA = if (foundStrictKey != -1) foundStrictKey else foundA
            if (foundQ != -1 && finalA != -1) {
                qIdx = foundQ; aIdx = finalA; optIdx.clear(); optIdx.putAll(foundOpts)
                return true
            }
            return false
        }

        fun extractQa(row: Map<Int, String>): Pair<String, String>? {
            if (qIdx != -1 && aIdx != -1) {
                val q = row[qIdx]?.trim() ?: ""
                var a = row[aIdx]?.trim() ?: ""
                val letter = a.lowercase().removeSuffix(".").trim()
                if (letter.length == 1 && letter in optIdx) {
                    val resolved = row[optIdx[letter]]?.trim()
                    if (!resolved.isNullOrBlank()) a = resolved
                }
                if (q.length >= 6 && a.isNotBlank() && q != a) return Pair(q, a)
                return null
            }
            val ordered = row.toSortedMap().values.map { it.trim() }.filter { it.isNotEmpty() }
            if (ordered.size < 2) return null
            if (ordered[0].lowercase() in listOf("no", "nomor", "id", "soal", "pertanyaan") &&
                ordered[1].lowercase() in listOf("soal", "pertanyaan", "jawaban", "kunci")) return null
            val start = if (ordered[0].matches(Regex("^\\d+\\.?$")) && ordered.size >= 3) 1 else 0
            val q = ordered[start]
            var a = if (ordered.size >= start + 5) ordered.last() else if (ordered.size > start + 1) ordered[start + 1] else ordered.last()
            val letter = a.lowercase().removeSuffix(".").trim()
            if (letter.length == 1 && letter[0] in 'a'..'e' && ordered.size >= start + 4) {
                val optPos = start + 1 + (letter[0] - 'a')
                if (optPos < ordered.size - 1) a = ordered[optPos]
            }
            return if (q.length >= 6 && a.isNotBlank() && q != a) Pair(q, a) else null
        }
    }

    private fun parseXlsx(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val shared = ArrayList<String>()
        openStream()?.use { s ->
            ZipInputStream(s).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (e.name == "xl/sharedStrings.xml") { readSharedStrings(zis, shared); break }
                    e = zis.nextEntry
                }
            }
        }
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        openStream()?.use { s ->
            ZipInputStream(s).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (e.name.startsWith("xl/worksheets/sheet") && e.name.endsWith(".xml")) {
                        val mapping = ColumnMapping()
                        val parser = Xml.newPullParser()
                        parser.setInput(zis, "UTF-8")
                        var ev = parser.eventType
                        var rowMap = mutableMapOf<Int, String>()
                        var fallbackCol = 0
                        var curColIdx = 0
                        var cellType: String? = null
                        var inV = false
                        var inT = false
                        val buf = StringBuilder()

                        while (ev != XmlPullParser.END_DOCUMENT) {
                            when (ev) {
                                XmlPullParser.START_TAG -> when (parser.name) {
                                    "row" -> { rowMap = mutableMapOf(); fallbackCol = 0 }
                                    "c" -> {
                                        cellType = parser.getAttributeValue(null, "t")
                                        val refIdx = colRefToIndex(parser.getAttributeValue(null, "r"))
                                        curColIdx = if (refIdx >= 0) refIdx else fallbackCol
                                        fallbackCol = curColIdx + 1
                                        buf.clear()
                                    }
                                    "v" -> inV = true
                                    "t" -> inT = true
                                }
                                XmlPullParser.TEXT -> if (inV || inT) buf.append(parser.text)
                                XmlPullParser.END_TAG -> when (parser.name) {
                                    "v" -> inV = false
                                    "t" -> inT = false
                                    "c" -> {
                                        val raw = buf.toString().trim()
                                        val v = if (cellType == "s") {
                                            val idx = raw.toIntOrNull()
                                            if (idx != null && idx in shared.indices) shared[idx] else raw
                                        } else raw
                                        if (v.isNotEmpty()) rowMap[curColIdx] = v
                                    }
                                    "row" -> {
                                        if (rowMap.isNotEmpty() && !mapping.detectHeader(rowMap)) {
                                            mapping.extractQa(rowMap)?.let { pair ->
                                                batch.add(QaEntry(sourceFile = fileName, question = pair.first, answer = pair.second))
                                                if (batch.size >= 500) {
                                                    total += db.insertQaBatch(batch); batch.clear()
                                                    onProgress("Tersimpan $total soal dari $fileName...")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            ev = parser.next()
                        }
                    }
                    e = zis.nextEntry
                }
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun readSharedStrings(input: InputStream, out: MutableList<String>) {
        val parser = Xml.newPullParser()
        parser.setInput(input, "UTF-8")
        var ev = parser.eventType
        val sb = StringBuilder()
        var inSi = false
        var inT = false
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "si") { inSi = true; sb.clear() }
                    else if (inSi && parser.name == "t") inT = true
                }
                XmlPullParser.TEXT -> if (inT) sb.append(parser.text)
                XmlPullParser.END_TAG -> {
                    if (parser.name == "t") inT = false
                    else if (parser.name == "si") { out.add(sb.toString().trim()); inSi = false }
                }
            }
            ev = parser.next()
        }
    }

    private fun parseCsv(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        val mapping = ColumnMapping()
        openStream()?.use { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { r ->
                var line: String?
                while (r.readLine().also { line = it } != null) {
                    val raw = line ?: continue
                    val delim = if (raw.count { it == ';' } > raw.count { it == ',' }) ';' else ','
                    val cols = raw.split(delim).map { it.trim().removeSurrounding("\"") }
                    val rowMap = cols.mapIndexed { idx, v -> idx to v }.toMap()
                    if (!mapping.detectHeader(rowMap)) {
                        mapping.extractQa(rowMap)?.let { pair ->
                            batch.add(QaEntry(sourceFile = fileName, question = pair.first, answer = pair.second))
                            if (batch.size >= 500) { total += db.insertQaBatch(batch); batch.clear(); onProgress("Tersimpan $total soal...") }
                        }
                    }
                }
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun parseJson(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val text = openStream()?.bufferedReader()?.use { it.readText() } ?: return 0
        val arr = JSONArray(text)
        val batch = ArrayList<QaEntry>(500)
        var total = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val q = o.optString("question", o.optString("soal", "")).trim()
            val a = o.optString("answer", o.optString("jawaban", "")).trim()
            if (q.isNotBlank() && a.isNotBlank()) {
                batch.add(QaEntry(sourceFile = fileName, question = q, answer = a))
                if (batch.size >= 500) { total += db.insertQaBatch(batch); batch.clear(); onProgress("Tersimpan $total soal...") }
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun parsePdf(context: Context, openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        PDFBoxResourceLoader.init(context.applicationContext)
        var total = 0
        openStream()?.use { s ->
            PDDocument.load(s).use { doc ->
                val stripper = PDFTextStripper()
                val pages = doc.numberOfPages
                val batch = ArrayList<QaEntry>(500)
                for (p in 1..pages) {
                    stripper.startPage = p; stripper.endPage = p
                    extractTextBlock(stripper.getText(doc), fileName, batch)
                    if (batch.size >= 200 || p % 10 == 0) {
                        total += db.insertQaBatch(batch); batch.clear()
                        onProgress("PDF hal $p/$pages • $total soal tersimpan...")
                    }
                }
                if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
            }
        }
        return total
    }

    private fun parseText(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val sb = StringBuilder()
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        openStream()?.use { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { r ->
                var line: String?
                var count = 0
                while (r.readLine().also { line = it } != null) {
                    sb.append(line).append('\n'); count++
                    if (count >= 200) {
                        extractTextBlock(sb.toString(), fileName, batch); sb.clear(); count = 0
                        if (batch.size >= 500) { total += db.insertQaBatch(batch); batch.clear(); onProgress("Tersimpan $total soal...") }
                    }
                }
                if (sb.isNotEmpty()) extractTextBlock(sb.toString(), fileName, batch)
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun extractTextBlock(text: String, fileName: String, out: MutableList<QaEntry>) {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var curQ = StringBuilder()
        for (line in lines) {
            val m = Regex("^(?:jawaban|kunci|answer|jwb)\\s*[:=\\-]\\s*(.+)$", RegexOption.IGNORE_CASE).find(line)
            if (m != null && curQ.isNotEmpty()) {
                val q = curQ.toString().replace(Regex("^\\d+[.)]\\s*"), "").trim()
                val a = m.groupValues[1].trim()
                if (q.length >= 6 && a.isNotBlank()) out.add(QaEntry(sourceFile = fileName, question = q, answer = a))
                curQ = StringBuilder()
            } else if (line.contains(" | ")) {
                val p = line.split(" | ", limit = 2)
                if (p.size == 2 && p[0].length >= 6 && p[1].isNotBlank()) out.add(QaEntry(sourceFile = fileName, question = p[0].trim(), answer = p[1].trim()))
            } else {
                if (curQ.length > 500) curQ = StringBuilder()
                if (curQ.isNotEmpty()) curQ.append(" ")
                curQ.append(line)
            }
        }
    }
}
