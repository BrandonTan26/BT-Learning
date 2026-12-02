package com.personal.btlearning

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var db: DatabaseHelper
    private lateinit var bgm: BgmManager

    private lateinit var etUrl: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var tvStatusBadge: TextView
    private lateinit var tvStatusInfo: TextView
    private lateinit var switchAutoQuick: SwitchCompat
    private lateinit var btnMateri: TextView
    private lateinit var btnRiwayat: TextView
    private lateinit var btnAction: TextView
    private lateinit var tvFooterVersion: TextView

    private val gradeShortcuts = listOf(
        Triple("C3", "id=2205", "https://alfalearning.sat.co.id/course/view.php?id=2205"),
        Triple("C4", "id=2272", "https://alfalearning.sat.co.id/course/view.php?id=2272"),
        Triple("A5", "id=2218", "https://alfalearning.sat.co.id/course/view.php?id=2218"),
        Triple("A6", "id=2270", "https://alfalearning.sat.co.id/course/view.php?id=2270"),
        Triple("C7&8", "id=2217", "https://alfalearning.sat.co.id/course/view.php?id=2217")
    )
    private val gradeButtons = mutableListOf<Pair<String, TextView>>()

    private var scanJob: Job? = null
    private var nextPageTriggerJob: Job? = null
    private var isScanning = false
    private var isCycleRunning = false
    private var waitingForNextPage = false
    private var currentPageUrl = "https://alfalearning.sat.co.id/"

    private var activeModuleRefresh: (() -> Unit)? = null
    private var activeUploadStatus: TextView? = null
    private var isUpdateDialogShowing = false
    private var lastUpdateCheckMs = 0L

    private val dbMetaUrl = "https://github.com/BrandonTan26/BT-Learning/releases/download/kisi-db-latest/db_meta.json"
    private val dbGzUrl = "https://github.com/BrandonTan26/BT-Learning/releases/download/kisi-db-latest/prebuilt_btlearning.db.gz"

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) handleFilesUpload(uris)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun boxBg(fillHex: String, radiusDp: Int = 12, strokeHex: String? = null, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            if (radiusDp > 0) cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }
    }

    private fun getAppVersionName(): String = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "BT-V.2.1 ULTIMATE"
    } catch (_: Exception) { "BT-V.2.1 ULTIMATE" }

    private fun getAppVersionCode(): Int = try {
        @Suppress("DEPRECATION")
        val pi = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode.toInt() else pi.versionCode
    } catch (_: Exception) { 1 }

    private fun installPrebuiltDbIfNeeded() {
        val dbFile = getDatabasePath("btlearning_v2.db")
        if (dbFile.exists() && dbFile.length() > 16384L) return
        try {
            dbFile.parentFile?.mkdirs()
            assets.open("prebuilt_btlearning.db").use { input ->
                FileOutputStream(dbFile).use { output -> input.copyTo(output) }
            }
            val manifestText = assets.open("prebuilt_manifest.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(manifestText)
            val builtInSet = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val name = arr.optString(i, "").trim()
                if (name.isNotEmpty()) builtInSet.add(name)
            }
            if (builtInSet.isNotEmpty()) {
                prefs.importedBuiltInFiles = prefs.importedBuiltInFiles + builtInSet
            }
            try {
                val metaText = assets.open("db_meta.json").bufferedReader().use { it.readText() }
                val metaVer = JSONObject(metaText).optString("version", "").trim()
                if (metaVer.isNotEmpty()) prefs.installedDbVersion = metaVer
            } catch (_: Exception) {}
        } catch (_: Exception) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0F172A")
        prefs = PrefsManager(this)
        installPrebuiltDbIfNeeded()
        db = DatabaseHelper(this)
        bgm = BgmManager(this)

        buildMainUi()
        setupWebView()
        refreshCounters()

        lifecycleScope.launch(Dispatchers.IO) {
            syncPrebuiltDbFromGithub(manualTrigger = false)
        }

        etUrl.setText(prefs.lastUrl)
        updateActiveGradeHighlight(prefs.lastUrl)
        webView.loadUrl(prefs.lastUrl)
    }

    override fun onResume() {
        super.onResume()
        bgm.startIfEnabled(prefs.bgmEnabled)
        val now = System.currentTimeMillis()
        if (!isUpdateDialogShowing && now - lastUpdateCheckMs > 30_000L) {
            lastUpdateCheckMs = now
            lifecycleScope.launch(Dispatchers.IO) {
                checkAppUpdate(showIfUpToDate = false)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        bgm.pause()
    }

    override fun onDestroy() {
        bgm.stop()
        super.onDestroy()
    }

    private fun updateActiveGradeHighlight(url: String) {
        gradeButtons.forEach { (key, btn) ->
            val active = url.contains(key, ignoreCase = true)
            if (active) {
                btn.background = boxBg("#2563EB", 9, "#60A5FA")
                btn.setTextColor(Color.WHITE)
            } else {
                btn.background = boxBg("#1E293B", 9, "#334155")
                btn.setTextColor(Color.parseColor("#CBD5E1"))
            }
        }
    }

    // ==================== MAIN UI ====================
    private fun buildMainUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        etUrl = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            hint = "https://alfalearning.sat.co.id/"
            setPadding(dp(12), 0, dp(12), 0)
            background = boxBg("#1E293B", 12, "#334155")
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) { navigateUrl(); true } else false
            }
        }
        fun topIcon(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(40)).apply { marginStart = dp(6) }
            gravity = Gravity.CENTER; text = label; textSize = 16f; setTextColor(Color.parseColor("#E2E8F0"))
            background = boxBg("#1E293B", 12, "#334155")
            setOnClickListener { onClick() }
        }
        val btnReload = topIcon("↻") { webView.reload() }
        val btnSettings = topIcon("⚙") { showSettingsDialog() }
        val btnGo = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginStart = dp(6) }
            gravity = Gravity.CENTER; text = "Buka"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(14), 0, dp(14), 0)
            background = boxBg("#2563EB", 12)
            setOnClickListener { navigateUrl() }
        }
        topBar.addView(etUrl); topBar.addView(btnReload); topBar.addView(btnSettings); topBar.addView(btnGo)
        root.addView(topBar)

        // Baris shortcut cepat Grade FT (C3, C4, A5, A6, C7&8)
        val gradeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(10), 0, dp(10), dp(8))
        }
        gradeButtons.clear()
        gradeShortcuts.forEachIndexed { idx, (label, idKey, targetUrl) ->
            val pill = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(30), 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                gravity = Gravity.CENTER
                text = label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#CBD5E1"))
                background = boxBg("#1E293B", 9, "#334155")
                setOnClickListener {
                    etUrl.setText(targetUrl)
                    updateActiveGradeHighlight(targetUrl)
                    webView.loadUrl(targetUrl)
                }
            }
            gradeButtons.add(idKey to pill)
            gradeBar.addView(pill)
        }
        root.addView(gradeBar)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
            max = 100; visibility = View.GONE
        }
        root.addView(progressBar)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(webView)

        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxBg("#FFFFFF", 0, "#E2E8F0", 1)
            setPadding(dp(12), dp(10), dp(12), dp(8))
            elevation = dp(10).toFloat()
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        tvStatusBadge = TextView(this).apply {
            text = "SIAP"; textSize = 10f; setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(4), dp(8), dp(4))
            background = boxBg("#DCFCE7", 8); setTextColor(Color.parseColor("#15803D"))
        }
        tvStatusInfo = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(6) }
            textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#334155"))
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
        }
        val tvAutoLbl = TextView(this).apply {
            text = "Auto"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#334155"))
            setPadding(dp(2), 0, dp(4), 0)
        }
        switchAutoQuick = SwitchCompat(this).apply {
            isChecked = prefs.autoPilotEnabled
            setOnCheckedChangeListener { _, checked ->
                prefs.autoPilotEnabled = checked
                refreshCounters()
                if (checked && !isScanning && currentPageUrl.contains("/mod/quiz/attempt.php", ignoreCase = true)) {
                    startScanning()
                }
            }
        }
        statusRow.addView(tvStatusBadge); statusRow.addView(tvStatusInfo); statusRow.addView(tvAutoLbl); statusRow.addView(switchAutoQuick)
        bottomPanel.addView(statusRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
        }
        btnMateri = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, Typeface.BOLD); text = "Materi (0)"
            setTextColor(Color.parseColor("#0F172A")); background = boxBg("#F8FAFC", 12, "#CBD5E1")
            setOnClickListener { showMateriDialog() }
        }
        btnRiwayat = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) }
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, Typeface.BOLD); text = "Riwayat (0)"
            setTextColor(Color.parseColor("#0F172A")); background = boxBg("#F8FAFC", 12, "#CBD5E1")
            setOnClickListener { showHistoryDialog() }
        }
        btnAction = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f)
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, Typeface.BOLD); text = "SCAN"
            setTextColor(Color.WHITE); background = boxBg("#2563EB", 12)
            setOnClickListener {
                when {
                    isScanning -> stopScanning("Dihentikan pengguna", playAlarm = false)
                    currentPageUrl.contains("/login/", ignoreCase = true) -> showNikPickerDialog()
                    else -> startScanning()
                }
            }
        }
        btnRow.addView(btnMateri); btnRow.addView(btnRiwayat); btnRow.addView(btnAction)
        bottomPanel.addView(btnRow)

        tvFooterVersion = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) }
            gravity = Gravity.CENTER
            text = "${getAppVersionName()} • Personal Unlimited"
            textSize = 10f
            setTextColor(Color.parseColor("#94A3B8"))
        }
        bottomPanel.addView(tvFooterVersion)

        root.addView(bottomPanel)
        setContentView(root)
    }

    // ==================== WEBVIEW SETUP ====================
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true
            useWideViewPort = true; loadWithOverviewMode = true
            setSupportMultipleWindows(false); javaScriptCanOpenWindowsAutomatically = false
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(object {
            @JavascriptInterface fun openNikPicker() { runOnUiThread { showNikPickerDialog() } }
        }, "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                request?.url?.toString()?.let { view?.loadUrl(it) }
                return true
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                currentPageUrl = url ?: currentPageUrl
                etUrl.setText(currentPageUrl)
                prefs.lastUrl = currentPageUrl
                updateActiveGradeHighlight(currentPageUrl)
                webView.evaluateJavascript(MoodleJs.BASE, null)
                updateContextForUrl(currentPageUrl)

                if (isScanning && prefs.autoPilotEnabled) {
                    when {
                        currentPageUrl.contains("/mod/quiz/summary.php", ignoreCase = true) -> {
                            waitingForNextPage = false
                            stopScanning("Sudah sampai halaman akhir (Summary)! Silakan cek ulang dan klik Finish.", playAlarm = true)
                        }
                        currentPageUrl.contains("/mod/quiz/review.php", ignoreCase = true) ||
                        currentPageUrl.contains("/mod/quiz/view.php", ignoreCase = true) -> {
                            waitingForNextPage = false
                            stopScanning("Kuis selesai!", playAlarm = true)
                        }
                        currentPageUrl.contains("/mod/quiz/attempt.php", ignoreCase = true) -> {
                            if (waitingForNextPage || !isCycleRunning) {
                                waitingForNextPage = false
                                nextPageTriggerJob?.cancel()
                                nextPageTriggerJob = lifecycleScope.launch {
                                    delay(350)
                                    if (isScanning && !isCycleRunning) runQuizScanCycle()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun navigateUrl() {
        var u = etUrl.text.toString().trim()
        if (u.isEmpty()) u = "https://alfalearning.sat.co.id/"
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        updateActiveGradeHighlight(u)
        webView.loadUrl(u)
    }

    private fun setStatus(badge: String, bgHex: String, txtHex: String, info: String) {
        tvStatusBadge.text = badge
        tvStatusBadge.background = boxBg(bgHex, 8)
        tvStatusBadge.setTextColor(Color.parseColor(txtHex))
        tvStatusInfo.text = info
    }

    private fun updateContextForUrl(url: String) {
        if (isScanning) return
        if (url.contains("/login/", ignoreCase = true)) {
            setStatus("LOGIN", "#DBEAFE", "#1D4ED8", "Tekan PILIH NIK untuk login otomatis")
            btnAction.text = "PILIH NIK"
            btnAction.background = boxBg("#2563EB", 12)
        } else {
            refreshCounters()
            btnAction.text = "SCAN"
            btnAction.background = boxBg("#2563EB", 12)
        }
    }

    private fun refreshCounters() {
        lifecycleScope.launch(Dispatchers.IO) {
            val modCount = db.getModuleCount()
            val qaCount = db.getQaCount()
            val histCount = db.getHistoryCount()
            withContext(Dispatchers.Main) {
                btnMateri.text = "Materi ($modCount)"
                btnRiwayat.text = "Riwayat ($histCount)"
                if (!isScanning && !currentPageUrl.contains("/login/", ignoreCase = true)) {
                    val aiTxt = if (prefs.aiCorrectionEnabled && prefs.geminiApiKey.isNotBlank()) "AI ON" else "Modul"
                    setStatus("SIAP", "#DCFCE7", "#15803D", "$modCount modul ($qaCount soal) • $aiTxt")
                }
            }
        }
    }

    // ==================== FAST TURBO AUTOPILOT + DOUBLE CROSSCHECK ====================
    private fun startScanning() {
        isScanning = true
        isCycleRunning = false
        waitingForNextPage = false
        btnAction.text = "STOP"
        btnAction.background = boxBg("#DC2626", 12)
        runQuizScanCycle()
    }

    private fun stopScanning(reason: String, playAlarm: Boolean) {
        isScanning = false
        isCycleRunning = false
        waitingForNextPage = false
        scanJob?.cancel()
        nextPageTriggerJob?.cancel()
        btnAction.text = if (currentPageUrl.contains("/login/", ignoreCase = true)) "PILIH NIK" else "SCAN"
        btnAction.background = boxBg("#2563EB", 12)
        refreshCounters()
        if (playAlarm) triggerFinishAlarm(reason)
        else Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
    }

    private suspend fun evalJsSuspend(script: String): String? {
        val deferred = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) {
            webView.evaluateJavascript(script) { res -> deferred.complete(res) }
        }
        return deferred.await()
    }

    private suspend fun solveSingleQuestion(
        q: ExtractedQuizQuestion,
        useAi: Boolean,
        isCrosscheck: Boolean
    ): Boolean {
        val labelPrefix = if (isCrosscheck) "CEK ULANG" else "SCAN"
        withContext(Dispatchers.Main) {
            setStatus("$labelPrefix No.${q.numberText}", "#FEF3C7", "#B45309", "Mencocokkan modul No.${q.numberText}...")
        }

        val candidates = db.findTopCandidatesForQuestion(q.questionText)
        val match = TextMatcher.findBestOptionMatch(q, candidates)

        var finalOption: ExtractedQuizOption? = null
        var finalBadge = ""
        var isAiBadge = false
        var histType = "BANK MODUL"
        var histConf = 100

        if (match != null && match.confidence >= 55) {
            finalOption = match.option
            finalBadge = "✓ ${match.confidence}% • MODUL"
            isAiBadge = false
            histType = "BANK MODUL"
            histConf = match.confidence
        } else if (useAi) {
            withContext(Dispatchers.Main) {
                setStatus("AI No.${q.numberText}", "#FEF9C3", "#854D0E", "AI menjawab No.${q.numberText}...")
            }
            val aiDec = GeminiHelper.verifyOrAnswer(prefs.geminiApiKey, q, match, prefs.geminiActiveModel)
            if (aiDec != null) {
                finalOption = aiDec.option
                finalBadge = "🤖 JAWABAN AI"
                isAiBadge = true
                histType = "JAWABAN AI"
                histConf = 88
            } else if (match != null) {
                finalOption = match.option
                finalBadge = "✓ ${match.confidence}% • MODUL"
                isAiBadge = false
                histType = "BANK MODUL"
                histConf = match.confidence
            }
        } else if (match != null) {
            finalOption = match.option
            finalBadge = "✓ ${match.confidence}% • MODUL"
            isAiBadge = false
            histType = "BANK MODUL"
            histConf = match.confidence
        }

        if (finalOption != null) {
            db.addHistory(
                QuizHistoryEntry(
                    questionNo = q.numberText,
                    question = q.questionText,
                    selectedAnswer = finalOption.labelText,
                    sourceType = histType,
                    confidence = histConf
                )
            )
            evalJsSuspend(MoodleJs.clickOpt(finalOption.inputId, finalBadge, isAiBadge))
            return true
        }
        return false
    }

    private fun runQuizScanCycle() {
        if (!isScanning || isCycleRunning) return
        isCycleRunning = true
        scanJob?.cancel()
        setStatus("SCAN...", "#FEF3C7", "#B45309", "Membaca soal di halaman...")

        webView.evaluateJavascript(MoodleJs.EXTRACT_Q) { raw ->
            if (!isScanning) { isCycleRunning = false; return@evaluateJavascript }
            val questions = parseQuestions(raw)
            if (questions.isEmpty()) {
                isCycleRunning = false
                if (currentPageUrl.contains("/mod/quiz/summary.php", ignoreCase = true)) {
                    stopScanning("Sudah sampai halaman akhir (Summary)! Silakan klik Finish.", playAlarm = true)
                } else {
                    stopScanning("Tidak ditemukan soal kuis di halaman ini.", playAlarm = false)
                }
                return@evaluateJavascript
            }

            scanJob = lifecycleScope.launch(Dispatchers.IO) {
                try {
                    var answered = 0
                    val useAi = prefs.aiCorrectionEnabled && prefs.geminiApiKey.isNotBlank()

                    for (q in questions) {
                        if (!isActive || !isScanning) break
                        if (solveSingleQuestion(q, useAi, isCrosscheck = false)) answered++
                        delay(40)
                    }

                    if (isActive && isScanning) {
                        delay(250)
                        val recheckRaw = evalJsSuspend(MoodleJs.EXTRACT_Q)
                        val unchecked = parseQuestions(recheckRaw).filter { q -> q.options.none { it.isChecked } }
                        for (q in unchecked) {
                            if (!isActive || !isScanning) break
                            if (solveSingleQuestion(q, useAi, isCrosscheck = true)) answered++
                            delay(80)
                        }
                    }

                    withContext(Dispatchers.Main) {
                        isCycleRunning = false
                        refreshCounters()
                        if (!isScanning) return@withContext
                        if (answered == 0) {
                            val err = GeminiHelper.lastError.ifBlank { "Tidak ada di modul & AI belum aktif/limit." }
                            stopScanning("0/${questions.size} terjawab! Cek Pengaturan AI: $err", playAlarm = false)
                        } else if (prefs.autoPilotEnabled) {
                            setStatus("NEXT ($answered/${questions.size})", "#DCFCE7", "#15803D", "Pindah halaman berikutnya...")
                            delay(300)
                            if (!isScanning) return@withContext
                            waitingForNextPage = true
                            webView.evaluateJavascript(MoodleJs.CLICK_NEXT_SAFE) { res ->
                                val cleanRes = res?.replace("\"", "")?.trim() ?: ""
                                if (cleanRes == "LAST_PAGE") {
                                    waitingForNextPage = false
                                    stopScanning(
                                        "Semua soal hingga halaman terakhir selesai diisi ($answered/${questions.size} di halaman ini).\n\nAuto Pilot berhenti sebelum Finish agar kamu bisa cek ulang.",
                                        playAlarm = true
                                    )
                                }
                            }
                        } else {
                            stopScanning("Halaman selesai dipindai ($answered/${questions.size} terjawab).", playAlarm = false)
                        }
                    }
                } catch (_: CancellationException) {
                    isCycleRunning = false
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        isCycleRunning = false
                        stopScanning("Error scan: ${e.message}", playAlarm = false)
                    }
                }
            }
        }
    }

    private fun parseQuestions(raw: String?): List<ExtractedQuizQuestion> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return try {
            val json = if (raw.startsWith("\"") && raw.endsWith("\"")) JSONTokener(raw).nextValue().toString() else raw
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val oa = o.getJSONArray("options")
                val opts = (0 until oa.length()).map { j ->
                    val x = oa.getJSONObject(j)
                    ExtractedQuizOption(x.getString("inputId"), x.getString("labelText"), x.optBoolean("isChecked", false))
                }
                ExtractedQuizQuestion(o.getString("domId"), o.getString("numberText"), o.getString("questionText"), opts)
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun triggerFinishAlarm(message: String) {
        if (prefs.finishAlarmEnabled) {
            try {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                RingtoneManager.getRingtone(applicationContext, uri)?.play()
            } catch (_: Exception) {
                try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100).startTone(ToneGenerator.TONE_PROP_BEEP2, 500) } catch (_: Exception) {}
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 120, 300), -1))
                } else {
                    @Suppress("DEPRECATION")
                    val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 120, 300), -1))
                    else @Suppress("DEPRECATION") v.vibrate(longArrayOf(0, 300, 120, 300), -1)
                }
            } catch (_: Exception) {}
        }
        AlertDialog.Builder(this)
            .setTitle("🔔 Kuis Selesai Diisi Auto")
            .setMessage(message)
            .setPositiveButton("Oke, Cek Manual", null)
            .show()
    }

    // ==================== AUTO-UPDATE POPUP ====================
    private suspend fun checkAppUpdate(showIfUpToDate: Boolean) {
        val rel = GithubApi.fetchLatestRelease()
        val currentCode = getAppVersionCode()
        withContext(Dispatchers.Main) {
            if (isFinishing || isDestroyed) return@withContext
            if (rel == null) {
                if (showIfUpToDate) Toast.makeText(this@MainActivity, "Belum ada rilis update di GitHub.", Toast.LENGTH_SHORT).show()
                return@withContext
            }
            if (rel.buildNumber <= currentCode) {
                if (showIfUpToDate) Toast.makeText(this@MainActivity, "✅ Aplikasi sudah versi terbaru (${getAppVersionName()})", Toast.LENGTH_SHORT).show()
                return@withContext
            }
            showUpdatePopupDialog(rel)
        }
    }

    private fun showUpdatePopupDialog(rel: AppReleaseInfo) {
        if (isUpdateDialogShowing) return
        isUpdateDialogShowing = true

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            background = boxBg("#FFFFFF", 18)
        }
        val pill = TextView(this).apply {
            text = "PEMBARUAN TERSEDIA"; textSize = 10f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#2563EB")); background = boxBg("#EFF6FF", 12, "#BFDBFE")
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val title = TextView(this).apply {
            text = "Versi Baru Siap Dipasang"; textSize = 18f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, dp(10), 0, dp(2))
        }
        val ver = TextView(this).apply {
            text = "${getAppVersionName()} → ${rel.versionTitle}"; textSize = 12f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#2563EB"))
            setPadding(0, 0, 0, dp(10))
        }
        val notesCard = TextView(this).apply {
            text = rel.notes.ifBlank { "Pembaruan fitur dan perbaikan stabilitas." }
            textSize = 12f; setTextColor(Color.parseColor("#334155"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = boxBg("#F8FAFC", 10, "#E2E8F0")
        }
        val dlBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(12) }
        }
        val tvDlStatus = TextView(this).apply {
            textSize = 12f; setTextColor(Color.parseColor("#475569")); visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        val needPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()
        val permWarn = TextView(this).apply {
            text = "Izin instalasi belum aktif. Aktifkan 'Izinkan dari sumber ini' di menu perizinan, lalu kembali ke aplikasi."
            textSize = 12f; setTextColor(Color.parseColor("#92400E"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = boxBg("#FEFCE8", 10, "#FDE047")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            visibility = if (needPerm) View.VISIBLE else View.GONE
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
        }
        val btnLater = TextView(this).apply {
            text = "Nanti"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val btnActionUpd = TextView(this).apply {
            text = if (needPerm) "Buka Izin Instalasi" else "Update & Install"
            textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE)
            background = boxBg("#2563EB", 14)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        btnRow.addView(btnLater); btnRow.addView(btnActionUpd)
        box.addView(pill); box.addView(title); box.addView(ver); box.addView(notesCard)
        box.addView(dlBar); box.addView(tvDlStatus); box.addView(permWarn); box.addView(btnRow)

        val dlg = AlertDialog.Builder(this).setView(box).create()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        btnLater.setOnClickListener { dlg.dismiss() }
        btnActionUpd.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
                btnActionUpd.text = "Update & Install"
                permWarn.visibility = View.GONE
                return@setOnClickListener
            }
            btnActionUpd.isEnabled = false
            btnActionUpd.alpha = 0.6f
            dlBar.visibility = View.VISIBLE
            tvDlStatus.visibility = View.VISIBLE
            tvDlStatus.text = "Mengunduh pembaruan... 0%"
            downloadAndInstallApk(rel,
                onProgress = { pct ->
                    dlBar.progress = pct
                    tvDlStatus.text = "Mengunduh pembaruan... $pct%"
                },
                onDone = { msg, ok ->
                    tvDlStatus.text = msg
                    if (ok) dlg.dismiss() else { btnActionUpd.isEnabled = true; btnActionUpd.alpha = 1f }
                }
            )
        }
        dlg.setOnDismissListener { isUpdateDialogShowing = false }
        dlg.show()
    }

    private fun downloadAndInstallApk(rel: AppReleaseInfo, onProgress: (Int) -> Unit, onDone: (String, Boolean) -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(rel.apkDownloadUrl).addHeader("User-Agent", "BTLearningApp").get().build()
                GithubApi.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        withContext(Dispatchers.Main) { onDone("Gagal unduh (HTTP ${resp.code})", false) }
                        return@launch
                    }
                    val body = resp.body ?: return@launch
                    val total = body.contentLength()
                    val apkFile = File(cacheDir, "BT-AH-Update.apk")
                    if (apkFile.exists()) apkFile.delete()

                    body.byteStream().use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(8192)
                            var read: Int
                            var dl = 0L
                            var lastPct = -1
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                dl += read
                                if (total > 0) {
                                    val pct = ((dl * 100) / total).toInt()
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        withContext(Dispatchers.Main) { onProgress(pct) }
                                    }
                                }
                            }
                        }
                    }

                    withContext(Dispatchers.Main) {
                        onDone("Membuka installer...", true)
                        val apkUri = FileProvider.getUriForFile(this@MainActivity, "$packageName.provider", apkFile)
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(apkUri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(intent)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onDone("Gagal: ${e.message}", false) }
            }
        }
    }

    // ==================== INSTANT SYNC 1 FILE DATABASE JADI DARI PABRIK GITHUB ====================
    private suspend fun syncPrebuiltDbFromGithub(manualTrigger: Boolean) {
        if (manualTrigger) {
            withContext(Dispatchers.Main) {
                activeUploadStatus?.visibility = View.VISIBLE
                activeUploadStatus?.text = "⚡ Mengecek paket database kisi-kisi terbaru..."
            }
        }
        try {
            val metaReq = Request.Builder().url(dbMetaUrl).addHeader("User-Agent", "BTLearningApp").get().build()
            var remoteVersion = ""
            var remoteModules = 0
            var remoteQa = 0

            GithubApi.client.newCall(metaReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (manualTrigger) {
                        withContext(Dispatchers.Main) {
                            activeUploadStatus?.text = "Paket database pabrik belum tersedia (HTTP ${resp.code})."
                        }
                    }
                    return
                }
                val obj = JSONObject(resp.body?.string() ?: "{}")
                remoteVersion = obj.optString("version", "").trim()
                remoteModules = obj.optInt("module_count", 0)
                remoteQa = obj.optInt("qa_count", 0)
            }

            if (remoteVersion.isBlank()) return

            if (!manualTrigger && remoteVersion == prefs.installedDbVersion && db.getQaCount() > 0) {
                return
            }
            if (manualTrigger && remoteVersion == prefs.installedDbVersion && db.getQaCount() >= remoteQa && remoteQa > 0) {
                withContext(Dispatchers.Main) {
                    activeUploadStatus?.text = "✅ Database sudah paling baru ($remoteModules modul • $remoteQa soal siap pakai)."
                }
                return
            }

            withContext(Dispatchers.Main) {
                activeUploadStatus?.visibility = View.VISIBLE
                activeUploadStatus?.text = "⚡ Memasang $remoteModules modul ($remoteQa soal) secara instan..."
                if (!isScanning && !currentPageUrl.contains("/login/", ignoreCase = true)) {
                    setStatus("SYNC", "#DBEAFE", "#1D4ED8", "Memasang $remoteModules modul siap pakai...")
                }
            }

            val tmpDb = File(cacheDir, "remote_kisi_${System.currentTimeMillis()}.db")
            try {
                val gzReq = Request.Builder().url(dbGzUrl).addHeader("User-Agent", "BTLearningApp").get().build()
                GithubApi.client.newCall(gzReq).execute().use { gzResp ->
                    if (!gzResp.isSuccessful) {
                        if (manualTrigger) {
                            withContext(Dispatchers.Main) {
                                activeUploadStatus?.text = "Gagal unduh database (HTTP ${gzResp.code})"
                            }
                        }
                        return
                    }
                    val stream = gzResp.body?.byteStream() ?: return
                    GZIPInputStream(stream).use { gis ->
                        FileOutputStream(tmpDb).use { fos ->
                            gis.copyTo(fos)
                        }
                    }
                }

                val (mergedCount, mergedMods) = db.mergeRemoteDatabase(tmpDb, prefs.importedBuiltInFiles)
                prefs.importedBuiltInFiles = mergedMods
                prefs.installedDbVersion = remoteVersion

                withContext(Dispatchers.Main) {
                    refreshCounters()
                    activeModuleRefresh?.invoke()
                    val msg = "✅ Siap pakai! ${mergedMods.size} modul ($mergedCount soal) langsung terpasang."
                    activeUploadStatus?.text = msg
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (tmpDb.exists()) tmpDb.delete()
            }
        } catch (e: Exception) {
            if (manualTrigger) {
                withContext(Dispatchers.Main) {
                    activeUploadStatus?.text = "Gagal sync: ${e.message}"
                }
            }
        }
    }

    // ==================== DIALOG: DAFTAR MATERI ====================
    private fun showMateriDialog() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = boxBg("#F8FAFC", 16)
        }
        val headerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val tvTitle = TextView(this).apply { text = "Daftar Materi"; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) }
        val tvSub = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#64748B")) }
        titleCol.addView(tvTitle); titleCol.addView(tvSub)

        val btnSync = TextView(this).apply {
            text = "↻"; textSize = 18f; setTextColor(Color.parseColor("#2563EB")); setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { lifecycleScope.launch(Dispatchers.IO) { syncPrebuiltDbFromGithub(manualTrigger = true) } }
        }
        val btnClose = TextView(this).apply { text = "✕"; textSize = 18f; setTextColor(Color.parseColor("#64748B")); setPadding(dp(10), dp(4), dp(4), dp(4)) }
        headerRow.addView(titleCol); headerRow.addView(btnSync); headerRow.addView(btnClose)
        root.addView(headerRow)

        val tvProg = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#2563EB")); visibility = View.GONE; setPadding(0, dp(6), 0, dp(4)) }
        activeUploadStatus = tvProg
        root.addView(tvProg)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10); bottomMargin = dp(10) }
        }
        val btnUpload = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            gravity = Gravity.CENTER; text = "+ Upload Excel/PDF"; textSize = 12f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE); background = boxBg("#2563EB", 10)
            setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        }
        val btnManual = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginStart = dp(8) }
            gravity = Gravity.CENTER; text = "+ Manual"; textSize = 12f; setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), 0, dp(14), 0); setTextColor(Color.parseColor("#0F172A")); background = boxBg("#FFFFFF", 10, "#CBD5E1")
            setOnClickListener { showManualAddQaDialog { activeModuleRefresh?.invoke() } }
        }
        actionRow.addView(btnUpload); actionRow.addView(btnManual)
        root.addView(actionRow)

        val rv = RecyclerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340))
            layoutManager = LinearLayoutManager(this@MainActivity)
        }
        var modules = emptyList<ModuleSummary>()
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val card = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    background = boxBg("#FFFFFF", 14, "#E2E8F0")
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
                }
                val aiBox = TextView(parent.context).apply {
                    text = "AI"; textSize = 11f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#2563EB")); background = boxBg("#EFF6FF", 10, "#BFDBFE")
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) }
                }
                val tvName = TextView(parent.context).apply {
                    id = android.R.id.text1
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
                    textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A"))
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                }
                val tvBadge = TextView(parent.context).apply {
                    id = android.R.id.text2
                    textSize = 11f; setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#15803D")); background = boxBg("#DCFCE7", 12)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                }
                card.addView(aiBox); card.addView(tvName); card.addView(tvBadge)
                return object : RecyclerView.ViewHolder(card) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, pos: Int) {
                val m = modules[pos]
                holder.itemView.findViewById<TextView>(android.R.id.text1).text = m.sourceFile.removeSuffix(".xlsx").removeSuffix(".pdf")
                holder.itemView.findViewById<TextView>(android.R.id.text2).text = "${m.count} Soal ›"
                holder.itemView.setOnClickListener { showModuleDetailDialog(m.sourceFile) }
            }
            override fun getItemCount(): Int = modules.size
        }
        rv.adapter = adapter
        root.addView(rv)

        fun loadModules() {
            lifecycleScope.launch(Dispatchers.IO) {
                val list = db.getModuleSummaries()
                val totalQa = db.getQaCount()
                withContext(Dispatchers.Main) {
                    modules = list
                    adapter.notifyDataSetChanged()
                    tvSub.text = "${list.size} modul ($totalQa soal) • Ketuk judul untuk membuka"
                    refreshCounters()
                }
            }
        }
        activeModuleRefresh = { loadModules() }
        loadModules()

        val dlg = AlertDialog.Builder(this).setView(root)
            .setNeutralButton("Hapus Semua") { _, _ ->
                db.clearAllQa()
                prefs.importedBuiltInFiles = emptySet()
                prefs.syncedGithubFiles = emptySet()
                prefs.installedDbVersion = ""
                refreshCounters()
            }
            .create()
        btnClose.setOnClickListener { dlg.dismiss() }
        dlg.setOnDismissListener { activeModuleRefresh = null; activeUploadStatus = null }
        dlg.show()
    }

    private fun showModuleDetailDialog(sourceFile: String) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)) }
        val etSearch = EditText(this).apply { hint = "Cari soal di modul ini..."; setSingleLine(true) }
        val rv = RecyclerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300))
            layoutManager = LinearLayoutManager(this@MainActivity)
        }
        var items = emptyList<QaEntry>()
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val card = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = boxBg("#FFFFFF", 10, "#E2E8F0")
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
                }
                val tvQ = TextView(parent.context).apply { id = android.R.id.text1; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) }
                val tvA = TextView(parent.context).apply { id = android.R.id.text2; textSize = 13f; setTextColor(Color.parseColor("#16A34A")); setPadding(0, dp(4), 0, 0) }
                card.addView(tvQ); card.addView(tvA)
                return object : RecyclerView.ViewHolder(card) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val it = items[pos]
                h.itemView.findViewById<TextView>(android.R.id.text1).text = it.question
                h.itemView.findViewById<TextView>(android.R.id.text2).text = "Jawaban: ${it.answer}"
            }
            override fun getItemCount(): Int = items.size
        }
        rv.adapter = adapter
        fun reload(q: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                val res = db.getQaByModule(sourceFile, q, 120)
                withContext(Dispatchers.Main) { items = res; adapter.notifyDataSetChanged() }
            }
        }
        reload("")
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { reload(s?.toString() ?: "") }
            override fun afterTextChanged(s: Editable?) {}
        })
        box.addView(etSearch); box.addView(rv)
        AlertDialog.Builder(this).setTitle(sourceFile).setView(box)
            .setNeutralButton("Hapus Modul") { _, _ -> db.deleteModule(sourceFile); activeModuleRefresh?.invoke() }
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun handleFilesUpload(uris: List<Uri>) {
        activeUploadStatus?.visibility = View.VISIBLE
        activeUploadStatus?.text = "Mengecek ${uris.size} file..."
        lifecycleScope.launch(Dispatchers.IO) {
            var total = 0
            val skipped = mutableListOf<String>()
            for (uri in uris) {
                try {
                    val fileName = StreamingFileParser.getFileName(this@MainActivity, uri)
                    if (db.isModuleExists(fileName)) {
                        skipped.add(fileName)
                        continue
                    }
                    total += StreamingFileParser.parseAndStore(this@MainActivity, uri, db) { msg ->
                        runOnUiThread { activeUploadStatus?.text = msg }
                    }
                } catch (e: Exception) {
                    runOnUiThread { Toast.makeText(this@MainActivity, "Gagal baca: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }
            withContext(Dispatchers.Main) {
                activeUploadStatus?.text = when {
                    skipped.isNotEmpty() && total == 0 -> "⚠️ Ditolak (modul duplikat): ${skipped.joinToString(", ")}"
                    skipped.isNotEmpty() -> "✅ +$total soal masuk • Ditolak duplikat: ${skipped.joinToString(", ")}"
                    else -> "✅ Selesai! +$total soal ditambahkan."
                }
                if (skipped.isNotEmpty()) {
                    Toast.makeText(this@MainActivity, "Modul sudah ada (ditolak): ${skipped.joinToString(", ")}", Toast.LENGTH_LONG).show()
                }
                activeModuleRefresh?.invoke()
            }
        }
    }

    private fun showManualAddQaDialog(onDone: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)) }
        val etQ = EditText(this).apply { hint = "Tulis pertanyaan..." }
        val etA = EditText(this).apply { hint = "Tulis jawaban benar..." }
        box.addView(etQ); box.addView(etA)
        AlertDialog.Builder(this).setTitle("Tambah Soal Manual").setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                val q = etQ.text.toString().trim(); val a = etA.text.toString().trim()
                if (q.isNotEmpty() && a.isNotEmpty()) { db.insertQaBatch(listOf(QaEntry(sourceFile = "Manual", question = q, answer = a))); onDone() }
            }.setNegativeButton("Batal", null).show()
    }

    // ==================== DIALOG: RIWAYAT KUIS ====================
    private fun showHistoryDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val history = db.getRecentHistory(80)
            withContext(Dispatchers.Main) {
                val root = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(16), dp(16), dp(14))
                    background = boxBg("#F8FAFC", 16)
                }
                val topRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
                col.addView(TextView(this@MainActivity).apply { text = "Riwayat Kuis"; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) })
                col.addView(TextView(this@MainActivity).apply { text = "${history.size} soal diproses"; textSize = 12f; setTextColor(Color.parseColor("#64748B")) })
                val btnClose = TextView(this@MainActivity).apply { text = "✕"; textSize = 18f; setTextColor(Color.parseColor("#64748B")); setPadding(dp(10), dp(4), dp(4), dp(4)) }
                topRow.addView(col); topRow.addView(btnClose)
                root.addView(topRow)

                val swRow = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(10), 0, dp(10))
                }
                val swTxt = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
                swTxt.addView(TextView(this@MainActivity).apply { text = "AI Cadangan Otomatis"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) })
                swTxt.addView(TextView(this@MainActivity).apply { text = "AI menjawab soal yang belum ada di Bank Modul"; textSize = 11f; setTextColor(Color.parseColor("#64748B")) })
                val sw = SwitchCompat(this@MainActivity).apply {
                    isChecked = prefs.aiCorrectionEnabled
                    setOnCheckedChangeListener { _, c -> prefs.aiCorrectionEnabled = c; refreshCounters() }
                }
                swRow.addView(swTxt); swRow.addView(sw)
                root.addView(swRow)

                val scroll = ScrollView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320))
                }
                val listBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                if (history.isEmpty()) {
                    listBox.addView(TextView(this@MainActivity).apply { text = "Belum ada riwayat jawaban."; setTextColor(Color.parseColor("#64748B")); setPadding(0, dp(24), 0, dp(24)); gravity = Gravity.CENTER })
                } else {
                    history.forEach { h ->
                        val card = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12))
                            background = boxBg("#FFFFFF", 14, "#E2E8F0")
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
                        }
                        val isAi = h.sourceType.contains("AI")
                        val pill = TextView(this@MainActivity).apply {
                            val noPrefix = if (h.questionNo.isNotBlank()) "No.${h.questionNo} • " else ""
                            text = "$noPrefix${h.sourceType}"
                            textSize = 10f; setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor(if (isAi) "#854D0E" else "#15803D"))
                            background = boxBg(if (isAi) "#FEF9C3" else "#DCFCE7", 8)
                            setPadding(dp(8), dp(3), dp(8), dp(3))
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        }
                        val tvQ = TextView(this@MainActivity).apply {
                            text = h.question.take(120); textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A"))
                            setPadding(0, dp(6), 0, dp(6))
                        }
                        val tvA = TextView(this@MainActivity).apply {
                            text = "Jawaban: ${h.selectedAnswer}"; textSize = 12f; setTextColor(Color.parseColor("#475569"))
                        }
                        card.addView(pill); card.addView(tvQ); card.addView(tvA)
                        listBox.addView(card)
                    }
                }
                scroll.addView(listBox)
                root.addView(scroll)

                val btnClear = TextView(this@MainActivity).apply {
                    text = "Bersihkan Sesi"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#DC2626"))
                    gravity = Gravity.END; setPadding(0, dp(10), dp(4), 0)
                }
                root.addView(btnClear)

                val dlg = AlertDialog.Builder(this@MainActivity).setView(root).create()
                btnClose.setOnClickListener { dlg.dismiss() }
                btnClear.setOnClickListener { db.clearHistory(); refreshCounters(); dlg.dismiss() }
                dlg.show()
            }
        }
    }

    // ==================== DIALOG: PENGATURAN ====================
    private fun showSettingsDialog() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        scroll.addView(root)

        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val hCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        hCol.addView(TextView(this).apply { text = "Pengaturan"; textSize = 19f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) })
        hCol.addView(TextView(this).apply { text = "AI Gemini, fitur cerdas & akun NIK"; textSize = 12f; setTextColor(Color.parseColor("#64748B")) })
        val btnClose = TextView(this).apply {
            text = "Tutup"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A"))
            background = boxBg("#FFFFFF", 12, "#CBD5E1"); setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        head.addView(hCol); head.addView(btnClose)
        root.addView(head)

        val vipCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14))
            background = boxBg("#FFFBEB", 14, "#F59E0B")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12); bottomMargin = dp(12) }
        }
        val vipBadge = TextView(this).apply {
            text = "👑 PERSONAL UNLIMITED"; textSize = 10f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE047")); background = boxBg("#0F172A", 8)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val aiReady = prefs.geminiApiKey.isNotBlank()
        vipCard.addView(vipBadge)
        vipCard.addView(TextView(this).apply { text = "BT-Learning • ${getAppVersionName()}"; textSize = 15f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")); setPadding(0, dp(8), 0, dp(2)) })
        vipCard.addView(TextView(this).apply { text = "Status AI: ${if (aiReady) "SIAP DIGUNAKAN" else "Belum diset"} • Tanpa Batas NIK"; textSize = 12f; setTextColor(Color.parseColor("#92400E")) })
        root.addView(vipCard)

        root.addView(TextView(this).apply { text = "PENGATURAN AI GEMINI (MANUAL / BAWAAN)"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#64748B")); setPadding(dp(4), 0, 0, dp(6)) })
        val aiCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
            background = boxBg("#EFF6FF", 14, "#93C5FD")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        val isCustomKey = prefs.geminiApiKey.isNotBlank() && prefs.geminiApiKey != BuildConfig.DEFAULT_GEMINI_KEY
        val tvAiStatus = TextView(this).apply {
            textSize = 12f; setTypeface(null, Typeface.BOLD)
            text = when {
                isCustomKey -> "✅ STATUS AI: AKTIF (API Key Manual)"
                BuildConfig.DEFAULT_GEMINI_KEY.isNotBlank() -> "✅ STATUS AI: AKTIF (Key Bawaan)"
                else -> "❌ STATUS AI: BELUM AKTIF (Masukkan API Key)"
            }
            setTextColor(Color.parseColor(if (prefs.geminiApiKey.isNotBlank()) "#15803D" else "#DC2626"))
        }
        val etApiKey = EditText(this).apply {
            hint = "Tempel API Key Gemini kamu (AIza...) biar tidak rebutan kuota"
            textSize = 12f
            setText(if (isCustomKey) prefs.geminiApiKey else "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val aiBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val btnTestAi = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1.2f)
            gravity = Gravity.CENTER; text = "⚡ Tes & Aktifkan"; textSize = 12f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE); background = boxBg("#16A34A", 10)
            setOnClickListener {
                val typed = etApiKey.text.toString().trim()
                prefs.geminiApiKey = typed
                val activeKey = prefs.geminiApiKey
                text = "⏳ Mengecek..."
                tvAiStatus.text = "⏳ Menghubungi server Gemini..."
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = GeminiHelper.testKey(activeKey)
                    withContext(Dispatchers.Main) {
                        text = "⚡ Tes & Aktifkan"
                        tvAiStatus.text = if (res.ok) "✅ STATUS AI: ${res.message}" else "❌ STATUS AI: ${res.message}"
                        tvAiStatus.setTextColor(Color.parseColor(if (res.ok) "#15803D" else "#DC2626"))
                        refreshCounters()
                        Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        val btnGetKey = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(8) }
            gravity = Gravity.CENTER; text = "🔑 Ambil Key"; textSize = 12f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1E3A8A")); background = boxBg("#FFFFFF", 10, "#93C5FD")
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/app/apikey")))
                } catch (_: Exception) {}
            }
        }
        aiBtnRow.addView(btnTestAi); aiBtnRow.addView(btnGetKey)
        aiCard.addView(tvAiStatus); aiCard.addView(etApiKey); aiCard.addView(aiBtnRow)
        root.addView(aiCard)

        root.addView(TextView(this).apply { text = "FITUR & PREFERENSI"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#64748B")); setPadding(dp(4), 0, 0, dp(6)) })
        val prefCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8))
            background = boxBg("#FFFFFF", 14, "#E2E8F0")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        fun prefSwitch(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
            val tCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) } }
            tCol.addView(TextView(this).apply { text = title; textSize = 14f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) })
            tCol.addView(TextView(this).apply { text = sub; textSize = 11f; setTextColor(Color.parseColor("#64748B")) })
            val sw = SwitchCompat(this).apply { isChecked = checked; setOnCheckedChangeListener { _, c -> onChange(c) } }
            row.addView(tCol); row.addView(sw)
            return row
        }
        prefCard.addView(prefSwitch("AI Cadangan Jawaban", "Jawab otomatis soal yang belum ada di Bank Modul", prefs.aiCorrectionEnabled) { prefs.aiCorrectionEnabled = it; refreshCounters() })
        prefCard.addView(prefSwitch("Auto Pilot Kuis", "Otomatis Next halaman hingga sebelum Finish", prefs.autoPilotEnabled) { prefs.autoPilotEnabled = it; switchAutoQuick.isChecked = it; refreshCounters() })
        prefCard.addView(prefSwitch("Musik Latar (BGM)", "Putar musik latar saat membuka aplikasi", prefs.bgmEnabled) { prefs.bgmEnabled = it; bgm.startIfEnabled(it) })
        prefCard.addView(prefSwitch("Alarm Selesai", "Bunyi & getar saat kuis selesai diisi", prefs.finishAlarmEnabled) { prefs.finishAlarmEnabled = it })
        root.addView(prefCard)

        root.addView(TextView(this).apply { text = "MANAJEMEN NIK & AUTO LOGIN (UNLIMITED)"; textSize = 11f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#64748B")); setPadding(dp(4), 0, 0, dp(6)) })
        val nikCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
            background = boxBg("#FFFFFF", 14, "#E2E8F0")
        }
        val etNik = EditText(this).apply { hint = "Masukkan NIK"; textSize = 13f }
        val etPw = EditText(this).apply { hint = "Password (opsional untuk Auto Login)"; textSize = 13f; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val nikListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun renderNiks() {
            nikListBox.removeAllViews()
            db.getAllNiks().forEach { acc ->
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
                r.addView(TextView(this).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); text = "${acc.nik} (${if (acc.password.isBlank()) "NIK saja" else "Auto Login"})"; textSize = 13f; setTextColor(Color.parseColor("#0F172A")) })
                r.addView(TextView(this).apply {
                    text = "Hapus"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#DC2626"))
                    setPadding(dp(10), dp(4), dp(4), dp(4))
                    setOnClickListener { db.deleteNik(acc.id); renderNiks() }
                })
                nikListBox.addView(r)
            }
        }
        renderNiks()
        val btnSaveNik = TextView(this).apply {
            text = "+ Simpan NIK"; textSize = 13f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            setTextColor(Color.WHITE); background = boxBg("#0F172A", 10); setPadding(0, dp(10), 0, dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(8) }
            setOnClickListener {
                val n = etNik.text.toString().trim()
                if (n.isNotEmpty()) { db.upsertNik(n, etPw.text.toString()); etNik.text.clear(); etPw.text.clear(); renderNiks() }
            }
        }
        nikCard.addView(etNik); nikCard.addView(etPw); nikCard.addView(btnSaveNik); nikCard.addView(nikListBox)
        root.addView(nikCard)

        val dlg = AlertDialog.Builder(this).setView(scroll).create()
        btnClose.setOnClickListener { dlg.dismiss() }
        dlg.show()
    }

    private fun showNikPickerDialog() {
        val niks = db.getAllNiks()
        if (niks.isEmpty()) { Toast.makeText(this, "Tambahkan NIK dulu di Pengaturan (⚙).", Toast.LENGTH_LONG).show(); showSettingsDialog(); return }
        val labels = niks.map { "${it.nik} ${if (it.password.isBlank()) "(Isi NIK saja)" else "(Auto Login)"}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Pilih NIK & Login Otomatis").setItems(labels) { _, i ->
            webView.evaluateJavascript(MoodleJs.autoLogin(niks[i].nik, niks[i].password), null)
        }.setNegativeButton("Batal", null).show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
