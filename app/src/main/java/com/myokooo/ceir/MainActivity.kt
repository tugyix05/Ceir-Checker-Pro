package com.myokooo.ceir

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.myokooo.ceir.data.AppDatabase
import com.myokooo.ceir.data.ScanEntity
import com.myokooo.ceir.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var loadingPanel: LinearLayout
    private lateinit var loadingText: TextView
    private lateinit var logText: TextView
    private val logLines = mutableListOf<String>()
    private lateinit var loadingBarContainer: LinearLayout
    private lateinit var errorPanel: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var errorBackBtn: Button

    private val CEIR_URL = "https://ceir.gov.mm/pay-tax"

    private var pendingImei1: String? = null
    private var pendingImei2: String? = null
    private var imeiSent = false
    private var booted = false

    /** CEIR TEST: selected UA sent to WebView + nativeApi. */
    private var chromeUA: String = ""
    private var uaMode: String = "A"
    private var checkStartMs: Long = 0L

    private fun uaForMode(mode: String, defaultUA: String): String = when (mode) {
        // B: Help Check method — full fake Pixel 8 / Chrome Mobile UA
        "B" -> "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        // C: untouched default WebView UA (control)
        "C" -> defaultUA
        // A: shipped method — real UA, only "; wv" stripped
        else -> defaultUA.replace("; wv", "")
    }

    private fun testLog(msg: String) {
        Log.d("CEIR", "TEST $msg")
        runOnUiThread {
            val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            logLines.add("[$ts] TEST $msg")
            if (logLines.size > 80) logLines.removeAt(0)
            if (::logText.isInitialized) logText.text = logLines.takeLast(12).joinToString("\n")
        }
    }

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val SEGMENT_COUNT = 16
    private val loadingSegments = mutableListOf<View>()
    private var loadingAnimHandler: Handler? = null
    private var loadingAnimRunnable: Runnable? = null
    private var loadingFillIndex = 0

    companion object {
        /** Set by ScannerActivity.resetAll(): destroy any in-progress CEIR WebView page. */
        @Volatile var resetSignal: Boolean = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)

            pendingImei1 = intent.getStringExtra("imei1")
            pendingImei2 = intent.getStringExtra("imei2")
            Log.d("CEIR", "Received IMEIs: $pendingImei1, $pendingImei2")

            webView = findViewById(R.id.webView)
            loadingPanel = findViewById(R.id.loadingPanel)
            loadingText = findViewById(R.id.loadingText)
            logText = findViewById(R.id.logText)
            logText.setOnClickListener { copyToClipboard(logLines.joinToString("\n")) }
            loadingBarContainer = findViewById(R.id.loadingBarContainer)
            errorPanel = findViewById(R.id.errorPanel)
            errorText = findViewById(R.id.errorText)
            errorBackBtn = findViewById(R.id.errorBackBtn)

            loadingPanel.visibility = View.VISIBLE
            errorPanel.visibility = View.GONE

            setupLoadingBar()
            startLoadingBarAnimation()

            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                // CEIR TEST: UA mode A/B/C from prefs (default A = shipped method)
                val prefs = getSharedPreferences("ceir_test", MODE_PRIVATE)
                uaMode = prefs.getString("ua_mode", "A") ?: "A"
                val defaultUA = userAgentString
                chromeUA = uaForMode(uaMode, defaultUA)
                userAgentString = chromeUA
                Log.d("CEIR", "TEST UA mode=$uaMode wv=${chromeUA.contains("; wv")}")
            }

            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

            webView.addJavascriptInterface(WebAppInterface(), "Android")

            // Forward JS console.log to logcat so content.js diagnostics
            // (sitekey source, token length) are visible via adb logcat -s CEIR.
            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                    Log.d("CEIR", "JS: ${msg.message()}")
                    return true
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // Boot once: inject immediately after page load.
                    // (2026-09-30) The 25s cf_clearance gate was REMOVED: phone logs
                    // proved the native OkHttp bridge succeeds without the cookie,
                    // so waiting up to 25s for it was pure latency.
                    if (!booted) {
                        booted = true
                        logClearanceOnce()
                        injectContentJs()
                        sendImeisToJs()
                    }
                }

                override fun onReceivedError(
                    view: WebView?, request: android.webkit.WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        showNativeError("Page load မရ — internet စစ်ပါ (${error?.description})")
                    }
                }
            }

            // CEIR TEST: UA toggle bar wiring
            val uaLabel = findViewById<TextView>(R.id.uaModeLabel)
            uaLabel.text = "UA: $uaMode"
            fun switchMode(mode: String) {
                if (mode == uaMode) { testLog("UA mode=$mode (already)"); return }
                uaMode = mode
                getSharedPreferences("ceir_test", MODE_PRIVATE).edit().putString("ua_mode", mode).apply()
                uaLabel.text = "UA: $mode"
                val def = android.webkit.WebSettings.getDefaultUserAgent(this)
                chromeUA = uaForMode(mode, def)
                webView.settings.userAgentString = chromeUA
                // Clean slate per mode: drop cookies/cache so clearance from the
                // previous mode cannot carry the next run.
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.CookieManager.getInstance().flush()
                webView.clearCache(true)
                booted = false; imeiSent = false
                loadingPanel.visibility = View.VISIBLE
                errorPanel.visibility = View.GONE
                startLoadingBarAnimation()
                checkStartMs = SystemClock.elapsedRealtime()
                testLog("UA switch mode=$mode cookies+cache cleared, reload")
                webView.loadUrl(CEIR_URL)
            }
            findViewById<Button>(R.id.uaBtnA).setOnClickListener { switchMode("A") }
            findViewById<Button>(R.id.uaBtnB).setOnClickListener { switchMode("B") }
            findViewById<Button>(R.id.uaBtnC).setOnClickListener { switchMode("C") }
            findViewById<Button>(R.id.altchaBtn).setOnClickListener { runAltchaCheck() }

            checkStartMs = SystemClock.elapsedRealtime()
            testLog("check start mode=$uaMode")
            webView.loadUrl(CEIR_URL)

            // Fix E: preload tac.json natively in the background (parallel with page load)
            preloadTac()

            errorBackBtn.setOnClickListener { goBackToScanner() }

            scheduleSync()

            // 120s ကြာမှ result မရောက်သေးရင် native error
            Handler(Looper.getMainLooper()).postDelayed({
                if (loadingPanel.visibility == View.VISIBLE) {
                    showNativeError("Timeout — ထပ်စမ်းပါ")
                }
            }, 120_000)

        } catch (e: Exception) {
            Log.e("CEIR", "onCreate error", e)
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        // Scanner Reset requested a completely fresh session → destroy this WebView page
        if (resetSignal) {
            resetSignal = false
            finish()
        }
    }

    /**
     * One-shot diagnostic: log whether Cloudflare issued cf_clearance.
     * Never blocks — the native bridge works without it (verified 2026-09-30).
     */

    // ================= CEIR TEST: ALTCHA native path =================
    // Old extension method: server gives a SHA-256 puzzle, app brute-forces
    // the number in code, solution goes as ?altcha= on IMEI/Verify.
    // No WebView, no Turnstile, no Kiwi on this path.
    @Volatile private var altchaRunning = false

    private fun runAltchaCheck() {
        if (altchaRunning) { testLog("ALTCHA already running"); return }
        val imeis = listOfNotNull(pendingImei1, pendingImei2).filter { it.isNotBlank() }
        if (imeis.isEmpty()) { testLog("ALTCHA no IMEI (open via Check/Rescan first)"); return }
        altchaRunning = true
        loadingPanel.visibility = View.VISIBLE
        errorPanel.visibility = View.GONE
        loadingText.text = "ALTCHA check..."
        startLoadingBarAnimation()
        findViewById<View>(R.id.uaBar).bringToFront()
        findViewById<View>(R.id.altchaBar).bringToFront()
        Thread {
            try {
                altchaAttempt(imeis, 1)
            } catch (e: Exception) {
                testLog("ALTCHA error ${e.javaClass.simpleName}: ${e.message}")
                runOnUiThread { loadingText.text = "ALTCHA error — log ကြည့်ပါ" }
            } finally {
                altchaRunning = false
                runOnUiThread { stopLoadingBarAnimation() }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun altchaHeaders(b: Request.Builder): Request.Builder {
        b.header("User-Agent", chromeUA.ifEmpty { "Mozilla/5.0" })
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Referer", "https://ceir.gov.mm/check-status")
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
        val cookie = try {
            android.webkit.CookieManager.getInstance().getCookie("https://ceir.gov.mm")
        } catch (e: Exception) { null }
        testLog("ALTCHA clearance present=${cookie != null && cookie.contains("cf_clearance")}")
        if (cookie != null) b.header("Cookie", cookie)
        return b
    }

    private fun altchaAttempt(imeis: List<String>, attempt: Int) {
        val t0 = SystemClock.elapsedRealtime()
        testLog("ALTCHA start attempt=$attempt n=${imeis.size} mode=$uaMode")
        // 1) challenge
        val chReq = altchaHeaders(Request.Builder()
            .url("https://ceir.gov.mm/openapi/API/Auth/altcha/altcha").get()).build()
        val (chCode, chText) = okHttp.newCall(chReq).execute().use { it.code to (it.body?.string() ?: "") }
        testLog("ALTCHA challenge status=$chCode${if (chCode == 403) " (403 blocked)" else ""}")
        if (chCode != 200) {
            testLog("ALTCHA result error challenge-http-$chCode body=${chText.take(160)}")
            runOnUiThread { loadingText.text = "ALTCHA challenge $chCode — log ကြည့်ပါ" }
            return
        }
        val ch = JSONObject(chText)
        val algorithm = ch.optString("algorithm")
        val challenge = ch.optString("challenge")
        val maxnumber = ch.optLong("maxnumber", -1)
        val salt = ch.optString("salt")
        val signature = ch.optString("signature")
        testLog("ALTCHA challenge ok algorithm=$algorithm maxnumber=$maxnumber")
        if (algorithm != "SHA-256" || challenge.isEmpty() || maxnumber < 0) {
            testLog("ALTCHA result error bad-challenge")
            return
        }
        // 2) solve: sha256hex(salt + n) == challenge, parallel chunks
        val solveStart = SystemClock.elapsedRealtime()
        val found = AtomicLong(-1)
        val threads = minOf(Runtime.getRuntime().availableProcessors(), 8).coerceAtLeast(1)
        val chunk = (maxnumber + 1 + threads - 1) / threads
        val workers = (0 until threads).map { t ->
            Thread {
                val md = MessageDigest.getInstance("SHA-256")
                val start = t * chunk
                val end = minOf(start + chunk - 1, maxnumber)
                var n = start
                while (n <= end && found.get() < 0) {
                    val hash = md.digest((salt + n).toByteArray(Charsets.UTF_8))
                    val hex = StringBuilder(64)
                    for (byte in hash) hex.append(String.format("%02x", byte))
                    if (hex.toString() == challenge) { found.set(n); break }
                    n++
                }
            }.apply { isDaemon = true; start() }
        }
        workers.forEach { it.join() }
        val took = SystemClock.elapsedRealtime() - solveStart
        val number = found.get()
        testLog("ALTCHA solve found=${number >= 0} number=$number took=${took}ms threads=$threads")
        if (number < 0) {
            testLog("ALTCHA result error no-solution")
            runOnUiThread { loadingText.text = "ALTCHA solve မရ — log ကြည့်ပါ" }
            return
        }
        // 3) verify with ?altcha=base64(solution)
        val solution = JSONObject()
            .put("algorithm", algorithm)
            .put("challenge", challenge)
            .put("number", number)
            .put("salt", salt)
            .put("signature", signature)
            .put("took", took)
        val param = Base64.encodeToString(solution.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val body = JSONArray(imeis).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val vReq = altchaHeaders(Request.Builder()
            .url("https://ceir.gov.mm/openapi/API/IMEI/Verify?altcha=" + URLEncoder.encode(param, "UTF-8"))
            .header("Origin", "https://ceir.gov.mm")
            .post(body)).build()
        val (vCode, vText) = okHttp.newCall(vReq).execute().use { it.code to (it.body?.string() ?: "") }
        testLog("ALTCHA verify status=$vCode${if (vCode == 403) " (403 blocked)" else ""}")
        if (vCode == 412 && attempt == 1) {
            testLog("ALTCHA verify 412 re-solve once (ext behaviour)")
            altchaAttempt(imeis, 2)
            return
        }
        if (vCode != 200) {
            testLog("ALTCHA result error verify-http-$vCode body=${vText.take(200)}")
            runOnUiThread { loadingText.text = "ALTCHA verify $vCode — log ကြည့်ပါ" }
            return
        }
        val count = try {
            val obj = JSONObject(vText)
            val list = obj.optJSONArray("IMEI_CHECK_LIST")
            if (list != null) {
                val keys = if (list.length() > 0) list.getJSONObject(0).keys().asSequence().joinToString(",") else ""
                testLog("ALTCHA result ok list=${list.length()} keys=$keys")
                list.length()
            } else {
                testLog("ALTCHA result ok no-list keys=${obj.keys().asSequence().joinToString(",")}")
                0
            }
        } catch (e: Exception) {
            testLog("ALTCHA result ok unparsed len=${vText.length}")
            0
        }
        testLog("ALTCHA done elapsed=${SystemClock.elapsedRealtime() - t0}ms")
        runOnUiThread { loadingText.text = "ALTCHA OK — result $count ခု (log tap = copy)" }
    }

    private fun logClearanceOnce() {
        try {
            val cookies = android.webkit.CookieManager.getInstance().getCookie("https://ceir.gov.mm")
            testLog("clearance present=${cookies != null && cookies.contains("cf_clearance")} mode=$uaMode")
        } catch (e: Exception) {
            Log.d("CEIR", "cf_clearance check failed")
        }
    }

    private fun sendImeisToJs() {
        if (pendingImei1 != null && !imeiSent) {
            imeiSent = true
            val imei1ToSend = pendingImei1
            val imei2ToSend = pendingImei2 ?: ""
            webView.postDelayed({
                try {
                    val js = "window.receiveImeis(" +
                            "${JSONObject.quote(imei1ToSend)}, " +
                            "${JSONObject.quote(imei2ToSend)});"
                    webView.evaluateJavascript(js, null)
                    Log.d("CEIR", "Sent IMEIs to content.js: $imei1ToSend, $imei2ToSend")
                } catch (e: Exception) {
                    Log.e("CEIR", "evaluateJavascript error", e)
                }
            }, 800)
        }
    }

    private fun setupLoadingBar() {
        loadingBarContainer.removeAllViews()
        loadingSegments.clear()
        for (i in 0 until SEGMENT_COUNT) {
            val seg = View(this)
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            if (i != 0) params.marginStart = 2
            seg.layoutParams = params
            seg.background = makeSegmentDrawable(false)
            loadingBarContainer.addView(seg)
            loadingSegments.add(seg)
        }
    }

    private fun makeSegmentDrawable(filled: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = 4f
            setColor(if (filled) 0xFFFFC400.toInt() else 0xFF1E293B.toInt())
        }
    }

    private fun startLoadingBarAnimation() {
        stopLoadingBarAnimation()
        loadingFillIndex = 0
        loadingAnimHandler = Handler(Looper.getMainLooper())
        loadingAnimRunnable = object : Runnable {
            override fun run() {
                for (i in loadingSegments.indices) {
                    loadingSegments[i].background = makeSegmentDrawable(i < loadingFillIndex)
                }
                loadingFillIndex = (loadingFillIndex + 1) % (SEGMENT_COUNT + 4)
                loadingAnimHandler?.postDelayed(this, 90)
            }
        }
        loadingAnimHandler?.post(loadingAnimRunnable!!)
    }

    private fun stopLoadingBarAnimation() {
        loadingAnimRunnable?.let { loadingAnimHandler?.removeCallbacks(it) }
        loadingAnimHandler = null
        loadingAnimRunnable = null
    }

    private data class TacInfo(val brand: String, val model: String)
    private val tacLock = Object()
    @Volatile private var tacMap: Map<String, TacInfo>? = null
    @Volatile private var tacPreloading = false

    /**
     * (2026-09-30, fix E) Parse tac.json (12.9MB, 255k entries) ONCE in a
     * background thread at startup and keep it in a native HashMap.
     * content.js calls Android.tacLookup(imei) instead of receiving the whole
     * 13MB file through evaluateJavascript on every check.
     */
    private fun preloadTac() {
        if (tacPreloading) return
        tacPreloading = true
        Thread {
            try {
                val t0 = SystemClock.elapsedRealtime()
                val json = assets.open("tac.json").bufferedReader().use { it.readText() }
                val obj = JSONObject(json)
                val map = HashMap<String, TacInfo>(obj.length())
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val e = obj.optJSONObject(k) ?: continue
                    val nk = k.replace("\\s+".toRegex(), "").lowercase(Locale.US)
                    map[nk] = TacInfo(e.optString("brand"), e.optString("model"))
                }
                synchronized(tacLock) { tacMap = map }
                Log.d("CEIR", "tac native ready: ${map.size} entries, ${SystemClock.elapsedRealtime() - t0}ms")
            } catch (e: Exception) {
                Log.e("CEIR", "tac preload failed", e)
            }
        }.apply { isDaemon = true; start() }
    }

    private fun injectContentJs() {
        try {
            val js = assets.open("content.js").bufferedReader().use { it.readText() }
            webView.evaluateJavascript(js, null)
            Log.d("CEIR", "content.js injected")
        } catch (e: Exception) {
            Log.e("CEIR", "content.js inject failed", e)
        }
    }

    private fun scheduleSync() {
        try {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(this).enqueueUniqueWork(
                SyncWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
            // Auto-sync: keep the 15-min background schedule enrolled.
            SyncWorker.schedulePeriodic(this)
        } catch (e: Exception) {
            Log.e("CEIR", "scheduleSync error", e)
        }
    }

    private fun onResultReceived(json: String) {
        stopLoadingBarAnimation()
        loadingPanel.visibility = View.GONE
        try {
            saveToDatabase(json)
        } catch (e: Exception) {
            Log.e("CEIR", "saveToDatabase error", e)
        }
    }

    private fun showNativeError(message: String) {
        stopLoadingBarAnimation()
        loadingPanel.visibility = View.GONE
        errorPanel.visibility = View.VISIBLE
        errorText.text = message
    }

    private fun goBackToScanner() {
        // ScannerActivity stays alive below in the back stack — finishing here
        // returns to it with the scanned IMEIs preserved, and destroys this WebView.
        finish()
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("IMEI", text))
            Toast.makeText(this, "Copy ✓", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e("CEIR", "copyToClipboard error", e)
        }
    }

    private fun saveToDatabase(json: String) {
        val obj = JSONObject(json)
        val device = obj.getJSONObject("deviceInfo")
        val imeiResults = obj.getJSONArray("imeiResults")
        lifecycleScope.launch {
            try {
                val deviceId = android.provider.Settings.Secure.getString(
                    contentResolver,
                    android.provider.Settings.Secure.ANDROID_ID
                )
                val imei1 = if (imeiResults.length() >= 1) imeiResults.getJSONObject(0).optString("imei") else ""
                val imei2 = if (imeiResults.length() >= 2) imeiResults.getJSONObject(1).optString("imei") else null
                val r1 = if (imeiResults.length() >= 1) imeiResults.getJSONObject(0) else null
                val r2 = if (imeiResults.length() >= 2) imeiResults.getJSONObject(1) else null

                val entity = ScanEntity(
                    deviceId = deviceId,
                    imei1 = imei1,
                    imei2 = imei2,
                    imei1Status = r1?.optString("imeiStatus"),
                    imei1TaxPayment = r1?.optString("taxPayment"),
                    imei1BlockingStatus = r1?.optString("blockingStatus"),
                    imei2Status = r2?.optString("imeiStatus"),
                    imei2TaxPayment = r2?.optString("taxPayment"),
                    imei2BlockingStatus = r2?.optString("blockingStatus"),
                    brand = device.optString("brand"),
                    model = device.optString("model"),
                    manufacturer = device.optString("manufacturer"),
                    operatingSystem = device.optString("operatingSystem"),
                    deviceType = device.optString("deviceType"),
                    allocationDate = device.optString("allocationDate")
                )
                val dao = AppDatabase.get(applicationContext).scanDao()
                // Item 12 — same-device dedup: order-insensitive IMEI pair match.
                // Found → update in place (timestamp + latest status), no new row.
                val existing = dao.findByImeiPair(imei1, imei2)
                if (existing != null) {
                    // CRITICAL FIX: the stored row keeps its own IMEI order,
                    // which may be REVERSED vs this scan. Map each result to the
                    // retained IMEI *value*, never to the new scan order —
                    // otherwise a status lands on the wrong IMEI.
                    fun resultFor(storedImei: String): JSONObject? = when (storedImei) {
                        imei1 -> r1
                        imei2 -> r2
                        else -> null
                    }
                    val s1 = resultFor(existing.imei1)
                    val s2 = existing.imei2?.let { resultFor(it) }
                    val updated = existing.copy(
                        imei1Status = s1?.optString("imeiStatus"),
                        imei1TaxPayment = s1?.optString("taxPayment"),
                        imei1BlockingStatus = s1?.optString("blockingStatus"),
                        imei2Status = s2?.optString("imeiStatus"),
                        imei2TaxPayment = s2?.optString("taxPayment"),
                        imei2BlockingStatus = s2?.optString("blockingStatus"),
                        brand = device.optString("brand"),
                        model = device.optString("model"),
                        manufacturer = device.optString("manufacturer"),
                        operatingSystem = device.optString("operatingSystem"),
                        deviceType = device.optString("deviceType"),
                        allocationDate = device.optString("allocationDate"),
                        scannedAt = System.currentTimeMillis(),
                        syncStatus = 0,
                        syncedAt = null
                    )
                    dao.insert(updated)
                } else {
                    dao.insert(entity)
                }
                scheduleSync()
            } catch (e: Exception) {
                Log.e("CEIR", "DB insert error", e)
            }
        }
    }

    inner class WebAppInterface {

        /**
         * TAC (first 8 IMEI digits) → brand/model from the preloaded native map.
         * Returns {"brand":"..","model":".."} or {}. content.js falls back to the
         * API's gsmaBrandName/gsmaModelName when empty.
         * Called on a WebView background thread; waits max ~2s for the preload.
         */
        @JavascriptInterface
        fun tacLookup(imei: String): String {
            return try {
                val tac = imei.take(8).replace("\\s+".toRegex(), "").lowercase(Locale.US)
                var map = synchronized(tacLock) { tacMap }
                if (map == null) {
                    val t0 = SystemClock.elapsedRealtime()
                    while (map == null && SystemClock.elapsedRealtime() - t0 < 2000) {
                        Thread.sleep(100)
                        map = synchronized(tacLock) { tacMap }
                    }
                }
                val e = map?.get(tac)
                if (e != null) JSONObject().put("brand", e.brand).put("model", e.model).toString()
                else "{}"
            } catch (ex: Exception) {
                "{}"
            }
        }

        /**
         * Native CEIR API call over OkHttp (separate TLS stack from WebView,
         * full browser-like headers, Chrome-like UA without "; wv").
         * content.js still solves the fresh single-use Turnstile token per call
         * in the WebView and passes it here; the token is never logged.
         *
         * Called on a WebView background thread → synchronous OkHttp is fine.
         * Returns JSON string: {"status":200,"ok":true,"text":"..."}.
         */
        @JavascriptInterface
        fun nativeApi(method: String, path: String, token: String, bodyJson: String?): String {
            return try {
                val sep = if (path.contains("?")) "&" else "?"
                val url = "https://ceir.gov.mm$path${sep}altchaData=" +
                        URLEncoder.encode(token, "UTF-8")
                val cookie = try {
                    android.webkit.CookieManager.getInstance().getCookie("https://ceir.gov.mm")
                } catch (e: Exception) {
                    null
                }
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", chromeUA.ifEmpty { "Mozilla/5.0" })
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Origin", "https://ceir.gov.mm")
                    .header("Referer", "https://ceir.gov.mm/pay-tax")
                    .header("Sec-Fetch-Site", "same-origin")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Dest", "empty")
                if (cookie != null) reqBuilder.header("Cookie", cookie)
                if (method == "POST") {
                    val body = (bodyJson ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
                    reqBuilder.post(body)
                } else {
                    reqBuilder.get()
                }
                okHttp.newCall(reqBuilder.build()).execute().use { resp ->
                    val text = try {
                        resp.body?.string() ?: ""
                    } catch (e: Exception) {
                        ""
                    }
                    Log.d("CEIR", "nativeApi $method $path → ${resp.code}")
                    if (resp.code == 403) testLog("403 on $path mode=$uaMode (clearance needed)")
                    JSONObject()
                        .put("status", resp.code)
                        .put("ok", resp.isSuccessful)
                        .put("text", text)
                        .toString()
                }
            } catch (e: Exception) {
                Log.e("CEIR", "nativeApi error", e)
                JSONObject()
                    .put("status", 0)
                    .put("ok", false)
                    .put("text", "native error: ${e.message}")
                    .toString()
            }
        }

        @JavascriptInterface
        fun onResult(json: String) {
            testLog("result ok mode=$uaMode elapsed=${SystemClock.elapsedRealtime() - checkStartMs}ms")
            runOnUiThread { onResultReceived(json) }
        }

        @JavascriptInterface
        fun onError(message: String) {
            testLog("result error mode=$uaMode elapsed=${SystemClock.elapsedRealtime() - checkStartMs}ms msg=$message")
            // content.js က overlay မှာ error card ပြပြီးသား — native loading ပဲ ဖျောက်
            runOnUiThread {
                stopLoadingBarAnimation()
                loadingPanel.visibility = View.GONE
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }

        @JavascriptInterface
        fun onLog(message: String) {
            runOnUiThread {
                val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                logLines.add("[$ts] $message")
                if (logLines.size > 80) logLines.removeAt(0)
                logText.text = logLines.takeLast(12).joinToString("\n")
            }
        }

        @JavascriptInterface
        fun onProgress(message: String) {
            Log.d("CEIR", "Progress: $message")
            runOnUiThread {
                if (message.contains("Turnstile") && message.contains("နှိပ်")) {
                    // Reveal the WebView so the Turnstile checkbox is clickable;
                    // the native loading panel was covering it.
                    stopLoadingBarAnimation()
                    loadingPanel.visibility = View.GONE
                    webView.visibility = View.VISIBLE
                    webView.bringToFront()
                    findViewById<View>(R.id.uaBar).bringToFront()
                    findViewById<View>(R.id.altchaBar).bringToFront()
                } else if (loadingPanel.visibility == View.VISIBLE) {
                    loadingText.text = message
                } else {
                    loadingPanel.visibility = View.VISIBLE
                    loadingText.text = message
                    startLoadingBarAnimation()
                }
            }
        }

        @JavascriptInterface
        fun copyText(text: String) {
            runOnUiThread { copyToClipboard(text) }
        }

        @JavascriptInterface
        fun goBack() {
            runOnUiThread { goBackToScanner() }
        }

    }

    override fun onDestroy() {
        super.onDestroy()
        stopLoadingBarAnimation()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        goBackToScanner()
    }
}
