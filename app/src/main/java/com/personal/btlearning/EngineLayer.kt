package com.personal.btlearning

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val buildNumber: Int,
    val versionTitle: String,
    val notes: String,
    val apkDownloadUrl: String
)

object GithubApi {
    const val KISI_URL = "https://api.github.com/repos/BrandonTan26/BT-Learning/contents/app/src/main/assets/kisi_kisi"
    const val RELEASE_URL = "https://api.github.com/repos/BrandonTan26/BT-Learning/releases/latest"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun fetchLatestRelease(): AppReleaseInfo? {
        return try {
            val req = Request.Builder()
                .url(RELEASE_URL)
                .addHeader("Accept", "application/vnd.github.v3+json")
                .addHeader("User-Agent", "BTLearningApp")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JSONObject(resp.body?.string() ?: "{}")
                val tag = obj.optString("tag_name", "")
                val title = obj.optString("name", tag)
                val notes = obj.optString("body", "Pembaruan fitur dan perbaikan stabilitas.")
                val buildNum = Regex("\\d+$").find(tag)?.value?.toIntOrNull() ?: 0
                val assets = obj.optJSONArray("assets") ?: JSONArray()
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        break
                    }
                }
                if (apkUrl.isNotBlank() && buildNum > 0) AppReleaseInfo(buildNum, title, notes, apkUrl) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}

object GeminiHelper {
    private val client = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val defaultModels = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-3.5-flash-lite"
    )
    private var cachedWorkingModel: String? = null

    data class AiDecision(val option: ExtractedQuizOption, val verifiedFromModul: Boolean)

    fun verifyOrAnswer(
        apiKey: String,
        question: ExtractedQuizQuestion,
        modulCandidate: TextMatcher.MatchResult?,
        preferredModel: String = ""
    ): AiDecision? {
        val cleanKey = apiKey.trim().removeSurrounding("\"").removeSurrounding("'")
        if (cleanKey.isBlank() || question.options.isEmpty()) return null
        if (cachedWorkingModel.isNullOrBlank() && preferredModel.isNotBlank()) {
            cachedWorkingModel = preferredModel
        }

        val opts = question.options.mapIndexed { i, o -> "${i + 1}. ${o.labelText}" }.joinToString("\n")
        val prompt = if (modulCandidate != null) {
            """
            Verifikator ujian Functional Test Alfamart (SOP toko, POS, FEFO/FIFO, aset, SMK3/K3).
            Kandidat dari Bank Modul (${modulCandidate.confidence}%): ${modulCandidate.matchedEntry.answer}
            Jika jawaban modul tepat pilih nomor opsinya, jika salah pilih nomor opsi yang benar.
            Wajib balas HANYA format: JAWABAN: <angka>

            Soal: ${question.questionText}
            Pilihan:
            $opts
            """.trimIndent()
        } else {
            """
            Trainer senior ujian Functional Test Alfamart (SOP toko, POS/void/retur, FEFO/FIFO, aset, SMK3/K3).
            Perhatikan kata "kecuali", "yang benar", atau angka SOP. Pilih SATU opsi paling tepat.
            Wajib balas HANYA format: JAWABAN: <angka>

            Soal: ${question.questionText}
            Pilihan:
            $opts
            """.trimIndent()
        }

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            put("generationConfig", JSONObject().put("temperature", 0.0).put("maxOutputTokens", 32))
        }

        val tryOrder = buildList {
            cachedWorkingModel?.let { add(it) }
            addAll(defaultModels)
        }.distinct().take(2)

        for (model in tryOrder) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .addHeader("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 429) {
                        Thread.sleep(900)
                        return@use
                    }
                    if (!resp.isSuccessful) return@use
                    cachedWorkingModel = model
                    val body = resp.body?.string() ?: return@use
                    val txt = JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text", "") ?: ""
                    val explicit = Regex("JAWABAN\\s*:\\s*(\\d+)", RegexOption.IGNORE_CASE).find(txt)?.groupValues?.get(1)?.toIntOrNull()
                    val num = explicit ?: Regex("\\d+").findAll(txt).lastOrNull()?.value?.toIntOrNull() ?: return@use
                    val idx = num - 1
                    if (idx in question.options.indices) {
                        val picked = question.options[idx]
                        val same = modulCandidate != null && picked.inputId == modulCandidate.option.inputId
                        return AiDecision(picked, same)
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }
}

object MoodleJs {
    const val BASE = """
        (function() {
            if (!document.getElementById('bt-unlock-style')) {
                var st = document.createElement('style');
                st.id = 'bt-unlock-style';
                st.innerHTML = '* { -webkit-user-select: text !important; user-select: text !important; }';
                document.head.appendChild(st);
            }
            if (!window.__btUnlocked) {
                window.__btUnlocked = true;
                ['copy','cut','paste','contextmenu','selectstart'].forEach(function(ev) {
                    window.addEventListener(ev, function(e) { e.stopPropagation(); }, true);
                });
            }
            window.open = function(url) { if (url) window.location.href = url; return window; };
            document.querySelectorAll('a[target="_blank"]').forEach(function(a) { a.removeAttribute('target'); });
            var loginBtn = document.querySelector('#loginbtn, button[type="submit"].btn-primary, button[type="submit"]');
            if (window.location.href.indexOf('login') !== -1 && loginBtn && !document.getElementById('bt-auto-nik-btn')) {
                var btn = document.createElement('button');
                btn.id = 'bt-auto-nik-btn';
                btn.type = 'button';
                btn.innerText = 'Pilih NIK & Login Otomatis';
                btn.style.cssText = 'width:100%;margin-top:10px;padding:12px;border-radius:10px;border:2px solid #2563EB;background:#FFFFFF;color:#2563EB;font-weight:700;font-size:14px;cursor:pointer;';
                btn.onclick = function() { if (window.AndroidBridge) window.AndroidBridge.openNikPicker(); };
                loginBtn.parentNode.insertBefore(btn, loginBtn.nextSibling);
            }
        })();
    """

    const val EXTRACT_Q = """
        (function() {
            var questions = [];
            var queNodes = document.querySelectorAll('.que');
            queNodes.forEach(function(qNode, idx) {
                var qTextEl = qNode.querySelector('.qtext');
                if (!qTextEl) return;
                var qText = (qTextEl.innerText || qTextEl.textContent || '').trim();
                var qNoEl = qNode.querySelector('.qno');
                var numText = qNoEl ? (qNoEl.innerText || '').trim() : String(idx + 1);
                var opts = [];
                var seenIds = {};
                var inputs = qNode.querySelectorAll('.answer input[type="radio"]:not(:disabled), .answer input[type="checkbox"]:not(:disabled)');
                inputs.forEach(function(inputEl, optIdx) {
                    if (!inputEl.id) inputEl.id = 'bt_opt_' + idx + '_' + optIdx;
                    if (seenIds[inputEl.id]) return;
                    seenIds[inputEl.id] = true;
                    var row = inputEl.closest('.r0, .r1, .d-flex, tr, li, p') || inputEl.parentElement;
                    var forLabel = document.querySelector('label[for="' + inputEl.id + '"]');
                    var labelEl = forLabel ||
                                  (row && (row.querySelector('[data-region="answer-label"] .flex-fill') ||
                                  row.querySelector('[data-region="answer-label"]') ||
                                  row.querySelector('label'))) || row;
                    var lblText = labelEl ? (labelEl.innerText || labelEl.textContent || '').trim() : '';
                    lblText = lblText.replace(/\s*(✓|🤖|TERVERIFIKASI|BANK MODUL|JAWABAN AI|AI KOREKSI)[^\n]*$/i, '').trim();
                    opts.push({ inputId: inputEl.id, labelText: lblText, isChecked: !!inputEl.checked });
                });
                if (qText && opts.length > 0) {
                    questions.push({ domId: qNode.id || ('q_' + idx), numberText: numText, questionText: qText, options: opts });
                }
            });
            return JSON.stringify(questions);
        })();
    """

    fun clickOpt(inputId: String, badgeText: String, isAiOnly: Boolean): String {
        val id = inputId.replace("'", "\\'")
        val b = badgeText.replace("'", "\\'")
        val borderColor = if (isAiOnly) "#EAB308" else "#16A34A"
        val bgColor = if (isAiOnly) "#FEF9C3" else "#DCFCE7"
        val badgeBg = if (isAiOnly) "#FACC15" else "#16A34A"
        val badgeTextColor = if (isAiOnly) "#1E293B" else "#FFFFFF"
        return """
            (function() {
                var inp = document.getElementById('$id');
                if (!inp) return false;
                try { inp.scrollIntoView({ behavior: 'auto', block: 'center' }); } catch(e) {}
                if (!inp.checked) inp.click();
                inp.checked = true;
                inp.dispatchEvent(new Event('input', { bubbles: true }));
                inp.dispatchEvent(new Event('change', { bubbles: true }));
                var row = inp.closest('.r0, .r1, .d-flex, tr, li, p') || inp.parentElement;
                if (row) {
                    var lbl = document.querySelector('label[for="$id"]') || row.querySelector('[data-region="answer-label"], label');
                    if (lbl && !inp.checked) lbl.click();
                    row.style.display = 'flex';
                    row.style.alignItems = 'center';
                    row.style.justifyContent = 'space-between';
                    row.style.gap = '8px';
                    row.style.border = '2px solid $borderColor';
                    row.style.borderRadius = '10px';
                    row.style.padding = '6px 8px';
                    row.style.marginBottom = '6px';
                    row.style.backgroundColor = '$bgColor';
                    var old = row.querySelector('.bt-right-badge');
                    if (old) old.remove();
                    var badge = document.createElement('span');
                    badge.className = 'bt-right-badge';
                    badge.innerText = '$b';
                    badge.style.cssText = 'margin-left:auto;flex-shrink:0;padding:3px 8px;border-radius:8px;background:$badgeBg;color:$badgeTextColor;font-size:10px;font-weight:800;white-space:nowrap;';
                    row.appendChild(badge);
                }
                return true;
            })();
        """
    }

    const val CLICK_NEXT_SAFE = """
        (function() {
            var np = document.querySelector('input[name="nextpage"]');
            if (np && String(np.value).trim() === '-1') return 'LAST_PAGE';
            var nextBtn = document.getElementById('mod_quiz-next-nav') ||
                          document.querySelector('input[name="next"], button[name="next"], .mod_quiz-next-nav, .submitbtns input[type="submit"]:last-of-type, .submitbtns button[type="submit"]:last-of-type');
            if (!nextBtn) return 'LAST_PAGE';
            var txt = (nextBtn.value || nextBtn.innerText || '').toLowerCase().trim();
            if (txt.indexOf('finish') !== -1 || txt.indexOf('selesai') !== -1 || txt.indexOf('akhir') !== -1) {
                return 'LAST_PAGE';
            }
            try { nextBtn.scrollIntoView({ behavior: 'auto', block: 'center' }); } catch(e) {}
            nextBtn.click();
            return 'NEXT_CLICKED';
        })();
    """

    fun autoLogin(nik: String, pw: String): String {
        val n = nik.replace("'", "\\'")
        val p = pw.replace("'", "\\'")
        return """
            (function() {
                var u = document.querySelector('#username, input[name="username"]');
                var pwEl = document.querySelector('#password, input[name="password"]');
                var btn = document.querySelector('#loginbtn, button[type="submit"]');
                if (u) { u.value = '$n'; u.dispatchEvent(new Event('input', {bubbles:true})); }
                if (pwEl && '$p'.length > 0) { pwEl.value = '$p'; pwEl.dispatchEvent(new Event('input', {bubbles:true})); }
                if (btn && '$p'.length > 0) { setTimeout(function(){ btn.click(); }, 300); }
            })();
        """
    }
}
