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
import android.webkit.RenderProcessGoneDetail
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
import androidx.activity.result.PickVisualMediaRequest
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.myokooo.ceir.data.AppDatabase
import com.myokooo.ceir.data.HistoryDedupe
import com.myokooo.ceir.data.ScanEntity
import com.myokooo.ceir.sync.SyncWorker
import kotlinx.coroutines.launch
import org.json.JSONObject
import android.util.Base64
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var turnstileProvider: TurnstileTokenProvider? = null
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
    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        fileChooserCallback?.onReceiveValue(if (uri == null) null else arrayOf(uri))
        fileChooserCallback = null
        testLog("photo-picker " + if (uri == null) "cancel" else "ok")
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
        while (logLines.size > 1000) logLines.removeAt(0) // vc51 log cap 1000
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
    private var themeDark: Boolean = true

    private val CEIR_URL = "https://ceir.gov.mm/pay-tax"

    private var pendingImei1: String? = null
    private var pendingIdCheck: Boolean = false
    private var pendingImei2: String? = null
    private var imeiSent = false
    private var booted = false
    // vc52: native timeout stage-reset + back guard + restored log state
    private val nativeTimeoutHandler = Handler(Looper.getMainLooper())
    private var nativeTimeoutRunnable: Runnable? = null
    @Volatile private var checkFinished = false
    private val checkingCount = java.util.concurrent.atomic.AtomicInteger(0)
    // vc53: mint in-flight count — back guard + timer cover mint phase too
    private val mintingCount = java.util.concurrent.atomic.AtomicInteger(0)
    private var panelRecoverCount = 0
    private var restoredLogsImported = false
    private fun resetNativeTimeout() {
        nativeTimeoutRunnable?.let { nativeTimeoutHandler.removeCallbacks(it) }
        val r = Runnable {
            // vc52: 600s from last stage progress; idle form / result / error never fires
            if (!checkFinished && errorPanel.visibility != View.VISIBLE &&
                (loadingPanel.visibility == View.VISIBLE || checkingCount.get() > 0 || mintingCount.get() > 0 || !booted)) {
                showNativeError("Timeout — ထပ်စမ်းပါ")
            }
        }
        nativeTimeoutRunnable = r
        nativeTimeoutHandler.postDelayed(r, 600_000)
    }
    private fun cancelNativeTimeout() {
        nativeTimeoutRunnable?.let { nativeTimeoutHandler.removeCallbacks(it) }
        nativeTimeoutRunnable = null
    }

    /** CEIR TEST: selected UA sent to WebView. */
    private var checkStartMs: Long = 0L

    // PANEL: real UA only, "; wv" stripped. No fake UA, cookies never cleared.

    private fun testLog(msg: String) {
        Log.d("CEIR", msg)
        runOnUiThread {
            val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            addLogLine("[$ts] $msg")
        }
    }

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
            themeDark = getSharedPreferences("ceir_theme", MODE_PRIVATE).getBoolean("dark", true)
            findViewById<View>(R.id.themeToggle).setOnClickListener {
                themeDark = !themeDark
                getSharedPreferences("ceir_theme", MODE_PRIVATE).edit().putBoolean("dark", themeDark).apply()
                applyTheme()
                try { webView.evaluateJavascript("window.__cxr_themeDark=" + themeDark + ";if(window.__cxr_setTheme)window.__cxr_setTheme(" + themeDark + ");", null) } catch (e: Exception) {}
            }

            panelRecoverCount = intent.getIntExtra("panelRecoverCount", 0)
            pendingImei1 = intent.getStringExtra("imei1")
            pendingIdCheck = intent.getBooleanExtra("idCheck", false)
            pendingImei2 = intent.getStringExtra("imei2")
            Log.d("CEIR", "Received IMEIs: $pendingImei1, $pendingImei2")

            webView = findViewById(R.id.webView)
            // vc47: token mint in fresh offscreen WebView per token (dex 1+2).
            turnstileProvider = TurnstileTokenProvider(this) { msg -> testLog(msg) }
            loadingPanel = findViewById(R.id.loadingPanel)
            loadingText = findViewById(R.id.loadingText)
            logText = findViewById(R.id.logText)
            try {
                val marker = getSharedPreferences("ceir_marker", MODE_PRIVATE)
                    .getString("last_marker", null)
                if (!marker.isNullOrBlank()) testLog(marker)
            } catch (_: Exception) {}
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
            filter.adapter = ArrayAdapter(this, R.layout.log_filter_closed,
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
            applyTheme()

            loadingPanel.visibility = View.VISIBLE
            errorPanel.visibility = View.GONE

            setupLoadingBar()
            startLoadingBarAnimation()

            // vc44: WebView settings dex-exact (TurnstileTokenProvider).
            // UA untouched: default keeps "; wv" so Cloudflare sees a real
            // WebView, not a spoofed browser (bot-signal mismatch).
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = false
                Log.d("CEIR", "UA wv=${userAgentString.contains("; wv")}")
            }

            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            android.webkit.CookieManager.getInstance().flush()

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
                    if (accept.contains("image")) {
                        // Albums photo picker (Private access UI), single image per evidence field
                        return try {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            ); true
                        } catch (e: Exception) {
                            fileChooserCallback = null; false
                        }
                    }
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
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    try {
                        val u = android.net.Uri.parse(url ?: "")
                        if ((u.host ?: "").contains("ird.gov.mm")) testLog("ird-nav ${u.host}${u.path}")
                    } catch (e: Exception) { }
                }

                // Dex-exact KPay open (PayTaxTabKt.handleUrl + launchKbzWithDelay):
                // http(s) stays in WebView; kbzpay:// and intent:// go to the
                // external KPay app; other schemes are swallowed.
                private fun handlePayUrl(url: String?): Boolean {
                    val u = url ?: return false
                    val lower = u.lowercase()
                    if (lower.startsWith("http://") || lower.startsWith("https://")) return false
                    if (lower.startsWith("kbzpay://") || lower.startsWith("intent://")) {
                        launchKbz(u)
                    } else {
                        testLog("pay-scheme-blocked ${android.net.Uri.parse(u).scheme}")
                    }
                    return true
                }

                private fun launchKbz(url: String) {
                    val uri = android.net.Uri.parse(url)
                    testLog("kpay-open ${uri.scheme}")
                    fun start(i: android.content.Intent) {
                        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(i)
                    }
                    try {
                        if (url.startsWith("intent://", ignoreCase = true)) {
                            val i = android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME)
                            i.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                            i.component = null
                            i.selector = null
                            if (i.`package` == packageName) throw SecurityException("Blocked self-targeted intent URI")
                            start(i)
                        } else if (uri.scheme.equals("kbzpay", ignoreCase = true)) {
                            start(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
                        } else {
                            throw SecurityException("Unsupported payment redirect scheme")
                        }
                        return
                    } catch (e: Exception) {
                        testLog("kpay-open direct fail, package try")
                    }
                    try {
                        if (!uri.scheme.equals("kbzpay", ignoreCase = true)) throw SecurityException("Unsupported fallback payment scheme")
                        start(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).setPackage("com.kbzbank.kpay"))
                        return
                    } catch (e: Exception) {
                        testLog("kpay-open package fail, deep link try")
                    }
                    try {
                        val q = if (url.contains("?")) url.substringAfter("?") else url
                        start(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("kbzpay://pay?" + q)))
                        return
                    } catch (e: Exception) {
                        testLog("kpay-open deep link fail, store try")
                    }
                    try {
                        start(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=com.kbzbank.kpay")))
                    } catch (e: Exception) {
                        testLog("kpay-open store fail")
                        Toast.makeText(this@MainActivity, "KPay app မတွေ့ဘူး", Toast.LENGTH_LONG).show()
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                    return handlePayUrl(request?.url?.toString())
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    return handlePayUrl(url)
                }

                override fun onReceivedHttpError(
                    view: WebView?, request: android.webkit.WebResourceRequest?,
                    errorResponse: android.webkit.WebResourceResponse?
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    try {
                        val u = request?.url
                        if (request?.isForMainFrame == true && (u?.host ?: "").contains("ird.gov.mm"))
                            testLog("ird-http ${errorResponse?.statusCode} ${u?.host}${u?.path}")
                    } catch (e: Exception) { }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // Boot once: inject immediately after page load.
                    // (2026-09-30) The 25s cf_clearance gate was REMOVED: phone logs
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

                // vc53: renderer death (7A field-proven crashed=true) ->
                // auto-rebuild panel (fresh activity, same IMEIs, check
                // resumes) instead of only a Retry screen. Max 2 auto
                // recoveries, then manual Retry error (no crash loop).
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    testLog("panel render-gone crashed=${detail?.didCrash()} recover=$panelRecoverCount")
                    checkingCount.set(0)
                    mintingCount.set(0)
                    try {
                        (view?.parent as? android.view.ViewGroup)?.removeView(view)
                        view?.destroy()
                    } catch (e: Exception) {}
                    if (panelRecoverCount < 2 && !isFinishing && !isDestroyed) {
                        testLog("panel auto-recover attempt=${panelRecoverCount + 1}")
                        val i = android.content.Intent(this@MainActivity, MainActivity::class.java).apply {
                            putExtra("imei1", pendingImei1); putExtra("imei2", pendingImei2 ?: "")
                            putExtra("idCheck", pendingIdCheck)
                            putExtra("panelRecoverCount", panelRecoverCount + 1)
                        }
                        finish(); startActivity(i)
                    } else {
                        showNativeError("WebView error — Retry နှိပ်ပါ")
                    }
                    return true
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

            findViewById<Button>(R.id.errorRetryBtn).setOnClickListener { WebAppInterface().retryCheck() }

            scheduleSync()

            // vc52: 600s native timer, reset on every stage progress
            // (mint 2 attempts + verify + device-data can legitimately
            // exceed the old 120s from onCreate on a slow check).
            resetNativeTimeout()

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

    private fun sendImeisToJs() {
        if ((pendingImei1 != null || pendingIdCheck) && !imeiSent) {
            imeiSent = true
            val imei1ToSend = pendingImei1
            val imei2ToSend = pendingImei2 ?: ""
            webView.postDelayed({
                try {
                    val js = if (pendingIdCheck) "window.__cxr_idCheckStart && window.__cxr_idCheckStart();"
                        else "window.receiveImeis(" +
                            "${JSONObject.quote(imei1ToSend)}, " +
                            "${JSONObject.quote(imei2ToSend)});"
                    webView.evaluateJavascript(js, null)
                    Log.d("CEIR", if (pendingIdCheck) "ID CHECK mode" else "Sent IMEIs to content.js")
                } catch (e: Exception) {
                    Log.e("CEIR", "evaluateJavascript error", e)
                }
            }, 800)
        }
    }

    private fun applyTheme() {
        val dark = themeDark
        fun c(darkColor: Int, lightColor: Int) = if (dark) darkColor else lightColor
        findViewById<View>(R.id.rootLayout).setBackgroundColor(c(0xFF0A0A0B.toInt(), 0xFFF4F7FD.toInt()))
        findViewById<TextView>(R.id.headerTitle).setTextColor(c(0xFFF5F5F4.toInt(), 0xFF0B1220.toInt()))
        findViewById<TextView>(R.id.headerSub).setTextColor(c(0xFFFFC400.toInt(), 0xFFB8860B.toInt()))
        val toggle = findViewById<View>(R.id.themeToggle)
        toggle.setBackgroundResource(if (dark) R.drawable.bg_theme_pill else R.drawable.bg_theme_pill_light)
        val sun = findViewById<TextView>(R.id.themeSun)
        val moon = findViewById<TextView>(R.id.themeMoon)
        sun.setBackgroundResource(if (dark) R.drawable.bg_theme_knob else 0)
        sun.setTextColor(if (dark) 0xFF000000.toInt() else 0xFF64748B.toInt())
        moon.setBackgroundResource(if (dark) 0 else R.drawable.bg_theme_knob)
        moon.setTextColor(if (dark) 0xFFA1A1AA.toInt() else 0xFF000000.toInt())
        for (id in listOf(R.id.chipClearance, R.id.chipTurnstile)) {
            val chip = findViewById<TextView>(id)
            chip.setBackgroundColor(c(0xFF1A1608.toInt(), 0xFFFFFBEB.toInt()))
            chip.setTextColor(c(0xFFFFC400.toInt(), 0xFF92400E.toInt()))
        }
        loadingPanel.setBackgroundColor(c(0xFF0A0A0B.toInt(), 0xFFEEF1F6.toInt()))
        loadingText.setTextColor(c(0xFFA1A1AA.toInt(), 0xFF64748B.toInt()))
        errorPanel.setBackgroundColor(c(0xFF0A0A0B.toInt(), 0xFFEEF1F6.toInt()))
        errorText.setTextColor(c(0xFFF87171.toInt(), 0xFFB3261E.toInt()))
        findViewById<Button>(R.id.errorRetryBtn).setTextColor(0xFF000000.toInt())
        try { webView.setBackgroundColor(c(0xFF0A0A0B.toInt(), 0xFFF4F7FD.toInt())) } catch (e: Exception) {}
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
            setColor(if (filled) 0xFFFFC400.toInt() else if (themeDark) 0xFF26262B.toInt() else 0xFFCBD5E1.toInt())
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
            webView.evaluateJavascript("window.__cxr_themeDark=" + themeDark + ";", null)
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
        // vc52: success hides any earlier native error panel, stops timer
        checkFinished = true
        cancelNativeTimeout()
        stopLoadingBarAnimation()
        loadingPanel.visibility = View.GONE
        errorPanel.visibility = View.GONE
        try {
            saveToDatabase(json)
        } catch (e: Exception) {
            Log.e("CEIR", "saveToDatabase error", e)
        }
    }

    private fun showNativeError(message: String) {
        cancelNativeTimeout()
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
                // vc37 History dedupe: same IMEI set + same result -> keep
                // existing row untouched (no duplicate, date kept); result
                // changed or 1->2 IMEI partial overlap -> update that row
                // in place, scannedAt = now so it moves to the top.
                val existing = HistoryDedupe.findMatch(dao.getAllOnce(), entity)
                if (existing != null) {
                    val merged = HistoryDedupe.merge(
                        existing, entity, System.currentTimeMillis()
                    )
                    if (merged != null) dao.insert(merged)
                } else {
                    dao.insert(entity)
                }
                scheduleSync()
            } catch (e: Exception) {
                Log.e("CEIR", "DB insert error", e)
            }
        }
    }

    /**
     * vc39 — register response ID, saved immediately with its IMEI row.
     * Existing row: newest ID wins, sync reopened. No row: minimal row
     * created so the ID is never lost; later check dedupe merges it.
     * Failure here must never break Register/Evidence/Pay flow.
     */
    private fun saveDeclarationIdToHistory(declarationId: String, imeisCsv: String) {
        val did = declarationId.trim()
        val imeis = imeisCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (did.isEmpty() || imeis.isEmpty()) return
        lifecycleScope.launch {
            try {
                val deviceId = android.provider.Settings.Secure.getString(
                    contentResolver,
                    android.provider.Settings.Secure.ANDROID_ID
                ) ?: "unknown"
                val incoming = ScanEntity(
                    deviceId = deviceId,
                    imei1 = imeis[0],
                    imei2 = imeis.getOrNull(1),
                    declarationId = did,
                    scannedAt = System.currentTimeMillis(),
                    syncStatus = 0
                )
                val dao = AppDatabase.get(applicationContext).scanDao()
                val existing = HistoryDedupe.findMatch(dao.getAllOnce(), incoming)
                if (existing == null) {
                    dao.insert(incoming)
                } else if (existing.declarationId?.trim() != did) {
                    dao.insert(
                        existing.copy(
                            declarationId = did,
                            scannedAt = System.currentTimeMillis(),
                            syncStatus = 0,
                            syncedAt = null
                        )
                    )
                }
                scheduleSync()
                Log.d("CEIR", "declarationId saved hasId=true")
            } catch (e: Exception) {
                Log.e("CEIR", "declarationId save error hasId=true", e)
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
        /**
         * vc47: content.js asks native to mint one Turnstile token in a
         * fresh offscreen WebView (check-status, serial queue, destroyed
         * after). Result returns via window.__cxr_tsNativeResult; token
         * value is never logged.
         */
        @JavascriptInterface
        fun mintTurnstileToken(
            reqId: String, action: String, sitekey: String,
            appearance: String, execution: String, dark: Boolean
        ) {
            val provider = turnstileProvider
            if (provider == null || reqId.isBlank() || action.isBlank() || sitekey.isBlank()) {
                runOnUiThread {
                    try {
                        webView.evaluateJavascript(
                            "window.__cxr_tsNativeResult && window.__cxr_tsNativeResult(" +
                                JSONObject.quote(reqId) + ",null," + JSONObject.quote("bridge-missing") + ");",
                            null
                        )
                    } catch (e: Exception) {}
                }
                return
            }
            mintingCount.incrementAndGet() // vc53 back guard covers mint
            runOnUiThread { resetNativeTimeout() } // vc52 stage progress
            provider.enqueue(reqId, action, sitekey, appearance, execution, dark) { token, error ->
                mintingCount.updateAndGet { if (it > 0) it - 1 else 0 }
                runOnUiThread {
                    // Never deliver a token into a non-CEIR page (e.g. IRD
                    // navigation while a mint was in flight).
                    val host = try { android.net.Uri.parse(webView.url ?: "").host } catch (e: Exception) { null }
                    if (host != "ceir.gov.mm") {
                        testLog("t_native_result_dropped host_ok=false")
                        return@runOnUiThread
                    }
                    try {
                        webView.evaluateJavascript(
                            "window.__cxr_tsNativeResult && window.__cxr_tsNativeResult(" +
                                JSONObject.quote(reqId) + "," +
                                (if (token != null) JSONObject.quote(token) else "null") + "," +
                                (if (error != null) JSONObject.quote(error) else "null") + ");",
                            null
                        )
                    } catch (e: Exception) {}
                }
            }
        }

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

        @JavascriptInterface
        fun onResult(json: String) {
            mark("run_end", "\"outcome\":\"ok\""); testLog("result ok elapsed=${SystemClock.elapsedRealtime() - checkStartMs}ms")
            runOnUiThread { onResultReceived(json) }
        }

        @JavascriptInterface
        fun onError(message: String) {
            testLog("result error elapsed=${SystemClock.elapsedRealtime() - checkStartMs}ms msg=$message")
            // content.js က overlay မှာ error card ပြပြီးသား — native loading ပဲ ဖျောက်
            runOnUiThread {
                checkFinished = true
                cancelNativeTimeout()
                stopLoadingBarAnimation()
                loadingPanel.visibility = View.GONE
                errorPanel.visibility = View.GONE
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

        /** vc52: content.js apiFetch in-flight count for back guard/timer. */
        @JavascriptInterface
        fun onChecking(active: Boolean) {
            if (active) {
                checkingCount.incrementAndGet()
                runOnUiThread { resetNativeTimeout() }
            } else {
                checkingCount.updateAndGet { if (it > 0) it - 1 else 0 }
            }
        }

        /** vc52: boot restores localStorage logs into native logLines so
         *  copy/download export includes the previous session. Cap 1000. */
        @JavascriptInterface
        fun onRestoredLogs(json: String) {
            runOnUiThread {
                if (restoredLogsImported) return@runOnUiThread
                restoredLogsImported = true
                try {
                    val arr = org.json.JSONArray(json)
                    val restored = mutableListOf<Pair<String, String>>()
                    val from = maxOf(0, arr.length() - 1000)
                    for (i in from until arr.length()) {
                        val line = arr.optString(i)
                        if (line.isNotBlank()) restored.add(logLevelOf(line) to line)
                    }
                    val merged = (restored + logLines).takeLast(1000)
                    logLines.clear(); logLines.addAll(merged)
                    renderLog()
                    testLog("restored logs n=${restored.size}")
                } catch (e: Exception) {
                    testLog("restored logs fail")
                }
            }
        }

        @JavascriptInterface
        fun onProgress(message: String) {
            Log.d("CEIR", "Progress: $message")
            runOnUiThread {
                resetNativeTimeout() // vc52 stage progress
                errorPanel.visibility = View.GONE // vc52: progress after timeout hides error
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
                    putExtra("imei1", pendingImei1); putExtra("imei2", pendingImei2 ?: ""); putExtra("idCheck", pendingIdCheck)
                }
                finish(); startActivity(i)
            }
        }
        @JavascriptInterface
        fun saveEvidenceImage(name: String, base64: String) {
            // Save compressed evidence to Pictures/CEIR Scanner via MediaStore
            // (no new permission on Android 10+; older falls back to app external dir).
            Thread {
                try {
                    val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
                    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    var saved = false
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        val values = android.content.ContentValues().apply {
                            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, safe)
                            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CEIR Scanner")
                            put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val uri = contentResolver.insert(
                            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            values.clear()
                            values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                            contentResolver.update(uri, values, null, null)
                            saved = true
                        }
                    }
                    if (!saved) {
                        val dir = java.io.File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "CEIR Scanner")
                        dir.mkdirs()
                        java.io.File(dir, safe).writeBytes(bytes)
                        saved = true
                    }
                    testLog("evidence-saved $safe ${bytes.size / 1024}KB")
                } catch (e: Exception) {
                    testLog("evidence-save-fail ${e.javaClass.simpleName}")
                }
            }.start()
        }
        @JavascriptInterface
        fun saveDeclarationId(declarationId: String, imeisCsv: String) {
            saveDeclarationIdToHistory(declarationId, imeisCsv)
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
        cancelNativeTimeout()
        turnstileProvider?.shutdown()
        turnstileProvider = null
        super.onDestroy()
        stopLoadingBarAnimation()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // vc52 back guard: while loading/checking, wait; result/error/idle normal
        if (!::errorPanel.isInitialized || !::loadingPanel.isInitialized) { goBackToScanner(); return }
        val busy = errorPanel.visibility != View.VISIBLE &&
            (loadingPanel.visibility == View.VISIBLE || checkingCount.get() > 0 || mintingCount.get() > 0 || !booted)
        if (busy) {
            Toast.makeText(this, "စစ်နေတုန်း — ခဏစောင့်", Toast.LENGTH_SHORT).show()
            return
        }
        goBackToScanner()
    }
}
