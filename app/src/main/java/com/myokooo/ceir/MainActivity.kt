package com.myokooo.ceir

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.ScrollView
import android.net.Uri
import android.webkit.ValueCallback
import androidx.activity.result.contract.ActivityResultContracts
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
    private val logLines = mutableListOf<Pair<String, String>>() // level to line
    private var logFilterLevel = "All"
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSaveText: String? = null
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = mutableListOf<Uri>()
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            data.data?.let { uris.add(it) }
            data.clipData?.let { cd -> for (i in 0 until cd.itemCount) cd.getItemAt(i).uri?.let { uris.add(it) } }
        }
        fileChooserCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        fileChooserCallback = null
    }
    private val saveTextLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument()
    ) { uri ->
        val text = pendingSaveText; pendingSaveText = null
        if (uri != null && text != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                Toast.makeText(this, "Saved ✓", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) { Toast.makeText(this, "Save မရ", Toast.LENGTH_SHORT).show() }
        }
    }
    private fun logLevelOf(line: String): String {
        val l = line.lowercase(Locale.US)
        return when {
            l.contains("err") || l.contains("error") || l.contains("fail") || (l.contains("status") && l.contains("500")) ||
                (l.contains("status") && l.contains("403")) || l.contains("timeout") -> "err"
            l.contains("warn") -> "warn"
            l.contains("_ok") || l.contains(" ok") || l.contains("✓") || (l.contains("status") && l.contains("200")) -> "ok"
            else -> "info"
        }
    }
    private fun addLogLine(line: String) {
        logLines.add(logLevelOf(line) to line)
        while (logLines.size > 300) logLines.removeAt(0)
        renderLog()
    }
    private fun renderLog() {
        if (!::logText.isInitialized) return
        val shown = logLines.filter { logFilterLevel == "All" || it.first == logFilterLevel }
        logText.text = shown.joinToString("\n") { it.second }
        findViewById<ScrollView>(R.id.logScroll)?.post {
            findViewById<ScrollView>(R.id.logScroll)?.fullScroll(View.FOCUS_DOWN)
        }
    }
    private fun allLogText(): String = logLines.joinToString("\n") { it.second }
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

    // PANEL: real UA only, "; wv" stripped. No fake UA, cookies never cleared.
    private fun uaForMode(mode: String, defaultUA: String): String = defaultUA.replace("; wv", "")

    private fun testLog(msg: String) {
        Log.d("CEIR", "TEST $msg")
        runOnUiThread {
            val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            addLogLine("[$ts] TEST $msg")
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
            logText.setOnClickListener { copyToClipboard(allLogText()) }
            val logScroll = findViewById<ScrollView>(R.id.logScroll)
            val logShowBtn = findViewById<android.widget.TextView>(R.id.logShowBtn)
            logShowBtn.setOnClickListener {
                val show = logScroll.visibility != View.VISIBLE
                logScroll.visibility = if (show) View.VISIBLE else View.GONE
                logShowBtn.text = if (show) "Hide" else "Show"
            }
            findViewById<android.widget.TextView>(R.id.logCopyBtn).setOnClickListener {
                copyToClipboard(allLogText())
                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
            }
            findViewById<android.widget.TextView>(R.id.logDownloadBtn).setOnClickListener {
                pendingSaveText = allLogText()
                saveTextLauncher.launch("ceir-log.txt")
            }
            val filter = findViewById<Spinner>(R.id.logFilter)
            filter.adapter = ArrayAdapter(this, R.layout.log_filter_item,
                listOf("All", "info", "ok", "warn", "err"))
            (filter.adapter as ArrayAdapter<String>).setDropDownViewResource(R.layout.log_filter_item)
            filter.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    logFilterLevel = listOf("All", "info", "ok", "warn", "err")[pos]
                    renderLog()
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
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
                uaMode = "A"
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
                    runOnUiThread { addLogLine(msg.message()) }
                    return true
                }
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: WebChromeClient.FileChooserParams?
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = filePathCallback
                    val accept = fileChooserParams?.acceptTypes?.firstOrNull { it.isNotBlank() } ?: "*/*"
                    val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        type = when {
                            accept.contains("image") -> "image/*"
                            accept.contains("json") -> "application/json"
                            else -> "*/*"
                        }
                        if (fileChooserParams?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                            putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                    }
                    return try {
                        fileChooserLauncher.launch(intent); true
                    } catch (e: Exception) {
                        fileChooserCallback = null; false
                    }
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // Boot once: inject immediately after page load.
                    // (2026-09-30) The 25s cf_clearance gate was REMOVED: phone logs
                    // proved the native OkHttp bridge succeeds without the cookie,
                    // so waiting up to 25s for it was pure latency.
                    if (!booted) waitClearanceThenBoot(0)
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

            checkStartMs = SystemClock.elapsedRealtime()
            // TURNSTILE METHOD (Phone direct 2026-12-21, smali evidence):
            // no cf_clearance gate, cookies kept. Boot Turnstile token flow
            // as soon as the real CEIR page loads; token goes to the API as
            // ?altchaData= per call. Site never shown: native panel covers.
            mark("t_cookies_kept", "\"cookie_present\":${clearanceCookie()}")
            webView.loadUrl(CEIR_URL)
            mark("run_start", "\"page_origin\":\"app-webview-panel\",\"tab_active\":true,\"net_type\":\"" + netType() + "\",\"vpn_on\":" + vpnOn())
            testLog("panel check start")

            // Fix E: preload tac.json natively in the background (parallel with page load)
            preloadTac()

            errorBackBtn.setOnClickListener { goBackToScanner() }
            findViewById<Button>(R.id.errorRetryBtn).setOnClickListener { WebAppInterface().retryCheck() }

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


    private fun mark(name: String, fields: String = "") {
        val line = "{\"marker\":\"$name\",\"t\":${SystemClock.elapsedRealtime() - checkStartMs}" +
            (if (fields.isEmpty()) "" else ",$fields") + "}"
        Log.d("CEIR", "[CEIR-MARK] $line")
        runOnUiThread {
            addLogLine("[CEIR-MARK] $line")
        }
    }
    private fun netType(): String = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "unknown"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "data"
            else -> "unknown"
        }
    } catch (e: Exception) { "unknown" }
    private fun vpnOn(): Boolean = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        cm?.getNetworkCapabilities(cm.activeNetwork)
            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    } catch (e: Exception) { false }
    private fun clearanceCookie(): Boolean = try {
        val c = android.webkit.CookieManager.getInstance().getCookie("https://ceir.gov.mm")
        c != null && c.contains("cf_clearance")
    } catch (e: Exception) { false }

    /** Clearance first, then Turnstile. Native panel covers the page the
     *  whole time; the original site is never shown. */
    private var clearanceStartMs = 0L
    private var clearanceTapShown = false
    private fun waitClearanceThenBoot(attempt: Int) {
        if (booted) return
        if (attempt == 0) {
            clearanceStartMs = SystemClock.elapsedRealtime()
            mark("t_clearance_start", "\"cookie_present_before\":${clearanceCookie()},\"fresh\":true")
        }
        // REAL clearance: boot ONLY when cf_clearance cookie actually present.
        // v1.5 bug: booted when title was not challenge even with no cookie
        // (cookie_present=false, duration 0) -> verify 403.
        if (attempt > 0 && clearanceCookie()) {
            booted = true
            val dur = SystemClock.elapsedRealtime() - clearanceStartMs
            mark("t_clearance_ok", "\"cookie_present\":${clearanceCookie()},\"duration_ms\":$dur,\"gate\":\"turnstile-direct\"")
            mark("t_clearance_tap", "\"required\":$clearanceTapShown")
            runOnUiThread {
                findViewById<TextView>(R.id.chipClearance).text = "✓ Clearance"
                loadingPanel.visibility = View.GONE
            }
            injectContentJs()
            sendImeisToJs()
            return
        }
        if (attempt >= 60) {
            mark("t_clearance_timeout", "\"cookie_present\":false,\"waited_ms\":${SystemClock.elapsedRealtime() - clearanceStartMs}")
            showNativeError("Clearance မရဘူး — WiFi/data စစ်ပြီး Retry နှိပ်ပါ")
            return
        }
        webView.evaluateJavascript("document.title") { title ->
            if (booted) return@evaluateJavascript
            val challenge = title != null && title.contains("Just a moment", true)
            if (!challenge) {
                // Page is real CEIR, no full-page challenge: boot Turnstile now.
                booted = true
                mark("t_clearance_ok", "\"cookie_present\":${clearanceCookie()},\"duration_ms\":${SystemClock.elapsedRealtime() - clearanceStartMs},\"gate\":\"turnstile-direct\"")
                runOnUiThread {
                    findViewById<TextView>(R.id.chipClearance).text = "✓ Turnstile direct"
                    loadingPanel.visibility = View.GONE
                }
                injectContentJs()
                sendImeisToJs()
                return@evaluateJavascript
            }
            runOnUiThread {
                loadingText.text = if (challenge) "Clearance စောင့်နေ... ${attempt}s" else "Clearance cookie စောင့်နေ... ${attempt}s"
                // Manual challenge: after 6s reveal tap area inside panel frame
                // (native header + log bar stay; site page itself never shown
                // as a page, only the challenge tap area).
                if (challenge && attempt >= 6 && !clearanceTapShown) {
                    clearanceTapShown = true
                    mark("t_clearance_tap", "\"required\":true,\"waited_ms\":${attempt * 1000}")
                    loadingPanel.visibility = View.GONE
                    webView.bringToFront()
                }
            }
            Handler(Looper.getMainLooper()).postDelayed({ waitClearanceThenBoot(attempt + 1) }, 1000)
        }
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
        /** cf_clearance present? Boolean only, value never leaves native. */
        @JavascriptInterface
        fun cookiePresent(): Boolean = clearanceCookie()

        @JavascriptInterface
        fun saveTextFile(name: String, text: String) {
            runOnUiThread {
                pendingSaveText = text
                try { saveTextLauncher.launch(name) } catch (e: Exception) {}
            }
        }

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

        /**
         * IRD submit (smali submitToIrd shape): POST form EncryptedPayload to
         * onlinepayment.ird.gov.mm, return {"status":..,"ok":..,"text":html}.
         * Payload value never logged.
         */
        @JavascriptInterface
        @JavascriptInterface
        fun openIrdPortal(encryptedPayload: String) {
            runOnUiThread {
                try {
                    val data = ("EncryptedPayload=" + java.net.URLEncoder.encode(encryptedPayload, "UTF-8")).toByteArray(Charsets.UTF_8)
                    webView.postUrl("https://onlinepayment.ird.gov.mm/transaction/ird/v2.0/request", data)
                } catch (e: Exception) { Log.e("CEIR", "openIrdPortal error", e) }
            }
        }

        @JavascriptInterface
        fun nativeIrd(encryptedPayload: String): String {
            return try {
                val form = okhttp3.FormBody.Builder()
                    .add("EncryptedPayload", encryptedPayload)
                    .build()
                val req = Request.Builder()
                    .url("https://onlinepayment.ird.gov.mm/transaction/ird/v2.0/request")
                    .header("Origin", "https://ceir.gov.mm")
                    .header("Referer", "https://ceir.gov.mm/pay-tax")
                    .header("User-Agent", chromeUA.ifEmpty { "Mozilla/5.0" })
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .post(form)
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    val text = try { resp.body?.string() ?: "" } catch (e: Exception) { "" }
                    Log.d("CEIR", "nativeIrd -> ${resp.code} len=${text.length}")
                    JSONObject().put("status", resp.code).put("ok", resp.isSuccessful).put("text", text).toString()
                }
            } catch (e: Exception) {
                Log.e("CEIR", "nativeIrd error", e)
                JSONObject().put("status", 0).put("ok", false).put("text", "native error: ${e.message}").toString()
            }
        }


        /** KBZ order (dex createKbzOrder exact): POST IRD pwa/order/create. */
        @JavascriptInterface
        fun nativeKbzOrder(processId: String, referenceId: String, amount: String, tin: String, taxType: String): String {
            return try {
                val body = JSONObject().put("referenceId", referenceId).put("amount", amount)
                    .put("processId", processId).put("tin", tin).put("taxType", taxType).toString()
                val req = Request.Builder()
                    .url("https://onlinepayment.ird.gov.mm/payment/kbz/pwa/order/create")
                    .header("Origin", "https://onlinepayment.ird.gov.mm")
                    .header("Referer", "https://onlinepayment.ird.gov.mm/payment/kbz/redirect")
                    .header("User-Agent", chromeUA.ifEmpty { "Mozilla/5.0" })
                    .header("Accept", "*/*").header("Content-Type", "application/json")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                okHttp.newCall(req).execute().use { resp ->
                    val text = try { resp.body?.string() ?: "" } catch (e: Exception) { "" }
                    Log.d("CEIR", "nativeKbzOrder -> ${resp.code} len=${text.length}")
                    JSONObject().put("status", resp.code).put("ok", resp.isSuccessful).put("text", text).toString()
                }
            } catch (e: Exception) {
                JSONObject().put("status", 0).put("ok", false).put("text", "native error: ${e.message}").toString()
            }
        }

        /** KBZ token (dex getKbzToken): parse redirectUrl appid/merch_code/prepay_id,
         *  POST api.kbzpay.com/web/gateway applyTokenForPWA. Sign formula UNKNOWN - not guessed. */
        @JavascriptInterface
        fun nativeKbzToken(redirectUrl: String): String {
            return try {
                val u = Uri.parse(redirectUrl)
                val biz = JSONObject().put("prepay_id", u.getQueryParameter("prepay_id") ?: "")
                    .put("merch_code", u.getQueryParameter("merch_code") ?: "")
                    .put("appid", u.getQueryParameter("appid") ?: "")
                val reqObj = JSONObject().put("biz_content", biz)
                    .put("nonce_str", java.util.UUID.randomUUID().toString().replace("-", ""))
                    .put("timestamp", (System.currentTimeMillis() / 1000).toString())
                    .put("sign_type", "SHA256").put("method", "kbz.payment.applyTokenForPWA").put("version", "1.0")
                val body = JSONObject().put("Request", reqObj).toString()
                val req = Request.Builder().url("https://api.kbzpay.com/web/gateway")
                    .header("Content-Type", "application/json")
                    .header("Origin", "https://onlinepayment.ird.gov.mm")
                    .header("Referer", "https://onlinepayment.ird.gov.mm/")
                    .header("User-Agent", chromeUA.ifEmpty { "Mozilla/5.0" })
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                okHttp.newCall(req).execute().use { resp ->
                    val text = try { resp.body?.string() ?: "" } catch (e: Exception) { "" }
                    val token = try { JSONObject(text).optJSONObject("Response")?.optString("token") ?: "" } catch (e: Exception) { "" }
                    Log.d("CEIR", "nativeKbzToken -> ${resp.code} hasToken=${token.isNotEmpty()}")
                    JSONObject().put("status", resp.code).put("ok", token.isNotEmpty()).put("token", token).toString()
                }
            } catch (e: Exception) {
                JSONObject().put("status", 0).put("ok", false).put("token", "").toString()
            }
        }

        /** Open KPay app via kbzpay:// (dex launchKbzWithDelay), package fallback market. */
        @JavascriptInterface
        fun openKbzPay(url: String) {
            runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    i.addCategory(Intent.CATEGORY_BROWSABLE); i.setPackage("com.kbzbank.kpay")
                    startActivity(i)
                } catch (e: Exception) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e2: Exception) {
                        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.kbzbank.kpay"))) } catch (e3: Exception) {}
                    }
                }
            }
        }

        @JavascriptInterface
        fun onResult(json: String) {
            mark("run_end", "\"outcome\":\"ok\""); testLog("result ok mode=$uaMode elapsed=${SystemClock.elapsedRealtime() - checkStartMs}ms")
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
                addLogLine("[$ts] $message")
            }
        }

        @JavascriptInterface
        fun onProgress(message: String) {
            Log.d("CEIR", "Progress: $message")
            runOnUiThread {
                if (message.contains("Turnstile") && message.contains("နှိပ်")) {
                    // PANEL: checkbox is inside the panel overlay already.
                    // Never reveal the original page.
                    stopLoadingBarAnimation()
                    loadingPanel.visibility = View.GONE
                    findViewById<TextView>(R.id.chipTurnstile).text = "Turnstile နှိပ်ပေးပါ"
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
        fun onPanelState(id: String, text: String, ok: Boolean) {
            runOnUiThread {
                val chip = if (id.contains("clear")) R.id.chipClearance else R.id.chipTurnstile
                findViewById<TextView>(chip).text = text
            }
        }
        @JavascriptInterface
        fun retryCheck() {
            runOnUiThread {
                // Cookies kept. Fresh activity, same IMEIs, panel path again.
                val i = android.content.Intent(this@MainActivity, MainActivity::class.java).apply {
                    putExtra("imei1", pendingImei1); putExtra("imei2", pendingImei2 ?: "")
                }
                finish(); startActivity(i)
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
