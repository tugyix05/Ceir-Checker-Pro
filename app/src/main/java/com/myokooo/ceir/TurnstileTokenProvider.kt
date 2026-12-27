package com.myokooo.ceir

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebViewClient
import android.view.Gravity
import android.widget.FrameLayout
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * vc47 dex form (items 1+2): fresh WebView per token, offscreen
 * 320x200dp, alpha 0.01, translationX -10000, check-status page,
 * mutex serial (FIFO queue, one active), destroyed after each token.
 *
 * UNKNOWN (dex classes missing, not invented): interactive dialog,
 * timeout job, injection trigger, bridge internals. Minimal proven
 * form used: inject on first page-finished, 40s token timeout kept
 * (existing app form), interactive = marker only, no dialog.
 * Native watchdog below is a deadlock safety guard only (page never
 * loads / JS never runs); it is not the dex timeout and never fires
 * on a normal mint (page load + api.js poll + 40s token window).
 * Token/sitekey values are never logged.
 */
class TurnstileTokenProvider(
    activity: Activity,
    private val log: (String) -> Unit
) {
    private val activityRef = WeakReference(activity)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Request>()
    private var active: Request? = null
    private var shutDown = false

    private class Request(
        val reqId: String,
        val action: String,
        val sitekey: String,
        val appearance: String,
        val execution: String,
        val dark: Boolean,
        val callback: (String?, String?) -> Unit
    ) {
        var webView: WebView? = null
        var lastInjectedUrl: String? = null
        var finished = false
        var attempt = 0 // vc53: 0 first, 1 auto-retry (all retryable codes)
        var watchdog: Runnable? = null
        var overlay: FrameLayout? = null // vc53 dex-form interactive dialog
        var dialogShown = false
    }

    /** Serial mutex: requests run one at a time, FIFO. Main thread. */
    fun enqueue(
        reqId: String, action: String, sitekey: String,
        appearance: String, execution: String, dark: Boolean,
        callback: (String?, String?) -> Unit
    ) {
        main.post {
            if (shutDown) {
                callback(null, "destroyed")
                return@post
            }
            queue.addLast(Request(reqId, action, sitekey, appearance, execution, dark, callback))
            log("t_native_queue action=$action queued=${queue.size} active=${active != null}")
            startNext()
        }
    }

    fun shutdown() {
        main.post {
            shutDown = true
            while (queue.isNotEmpty()) {
                val r = queue.removeFirst()
                if (!r.finished) { r.finished = true; r.callback(null, "destroyed") }
            }
            active?.let { finish(it, null, "destroyed") }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startNext() {
        if (active != null || queue.isEmpty()) return
        val activity = activityRef.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            while (queue.isNotEmpty()) {
                val r = queue.removeFirst()
                if (!r.finished) { r.finished = true; r.callback(null, "destroyed") }
            }
            return
        }
        val req = queue.removeFirst()
        active = req
        startAttempt(req)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startAttempt(req: Request) {
        // vc52: WebView create/addView/loadUrl failure -> error callback, no crash
        try {
            startAttemptInner(req)
        } catch (e: Exception) {
            log("t_native_start_err action=${req.action} code=webview-create-fail")
            finish(req, null, "webview-create-fail")
        }
    }

    private fun startAttemptInner(req: Request) {
        val activity = activityRef.get() ?: run { finish(req, null, "destroyed"); return }
        req.lastInjectedUrl = null
        val density = activity.resources.displayMetrics.density
        val wv = WebView(activity)
        req.webView = wv
        // Dex offscreen container: 320x200dp, alpha 0.01, translationX -10000.
        wv.layoutParams = FrameLayout.LayoutParams(
            (320 * density).toInt(), (200 * density).toInt()
        )
        wv.alpha = 0.01f
        wv.translationX = -10000f
        // vc55 mockup: no scrollbar, theme bg (no white flash before inject)
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.setBackgroundColor(if (req.dark) 0xFF0A0A0B.toInt() else 0xFFF4F7FD.toInt())
        // vc44 dex-exact WebView settings; UA untouched (default, "; wv" kept).
        wv.settings.apply {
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
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        CookieManager.getInstance().flush()
        wv.addJavascriptInterface(Bridge(req), "TurnstileBridge")
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?, request: WebResourceRequest?
            ): Boolean {
                val scheme = request?.url?.scheme?.lowercase() ?: return true
                // http(s) stays (panel form); other schemes blocked.
                return scheme != "https" && scheme != "http"
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                // Inject once per page URL; a redirect (e.g. challenge ->
                // check-status) re-injects in the new page, same URL never.
                if (req.finished || url == null || url == req.lastInjectedUrl) return
                req.lastInjectedUrl = url
                log("t_native_page action=${req.action} page=check-status")
                view?.evaluateJavascript(mintScript(req), null)
            }

            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    log("t_native_page_err action=${req.action} code=page-load")
                    finish(req, null, "page-load")
                }
            }

            // vc52: mint renderer death -> error callback (JS retry mints
            // fresh), dead view destroyed in finish(), process survives.
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                log("t_native_render_gone action=${req.action} crashed=${detail?.didCrash()}")
                finish(req, null, "render-gone")
                return true
            }
        }
        // Overlay on decorView: no panel layout shift.
        (activity.window.decorView as ViewGroup).addView(wv)
        val watchdog = Runnable {
            log("t_native_watchdog action=${req.action} code=timeout")
            finish(req, null, "timeout")
        }
        req.watchdog = watchdog
        main.postDelayed(watchdog, WATCHDOG_MS)
        log("t_native_fresh action=${req.action} page=check-status size=320x200 alpha=0.01 tx=-10000")
        wv.loadUrl(CHECK_STATUS_URL)
    }

    // vc53: Cloudflare retryable families + local timeout/api/render-gone.
    private fun isRetryable(error: String?): Boolean {
        if (error == null) return false
        if (error in setOf("110600", "110620", "200500", "timeout", "api-not-ready", "render-gone")) return true
        return error.length == 6 && error.all { it.isDigit() } &&
            (error.startsWith("300") || error.startsWith("600"))
    }

    // vc53 dex-form dialog (exact dex dialog class missing UNKNOWN, not
    // claimed dex-exact): move the SAME mint WebView onscreen in a dim
    // overlay so the checkbox is visible+tappable. No second mint, token
    // single-use untouched. Dismissed in finish()/retry destroy path.
    private fun showInteractive(req: Request, reason: String) {
        main.post {
            if (req.finished || req.dialogShown) return@post
            val activity = activityRef.get() ?: return@post
            val wv = req.webView ?: return@post
            try {
                req.dialogShown = true
                val density = activity.resources.displayMetrics.density
                val overlay = FrameLayout(activity)
                overlay.setBackgroundColor(0x00000000) // vc55: transparent, header/log stay visible
                overlay.isClickable = true
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.alpha = 1f
                wv.translationX = 0f
                overlay.addView(wv, FrameLayout.LayoutParams(
                    (320 * density).toInt(), (200 * density).toInt(), Gravity.CENTER))
                (activity.window.decorView as ViewGroup).addView(overlay,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT))
                req.overlay = overlay
                log("t_native_dialog action=${req.action} reason=$reason shown=true")
            } catch (e: Exception) {
                req.dialogShown = false
                log("t_native_dialog_err action=${req.action} code=dialog-fail")
            }
        }
    }

    private fun hideInteractive(req: Request) {
        try {
            req.overlay?.let { ov ->
                (ov.parent as? ViewGroup)?.removeView(ov)
            }
        } catch (e: Exception) {}
        req.overlay = null
        req.dialogShown = false
    }

    private fun finish(req: Request, token: String?, error: String?) {
        main.post {
            if (req.finished) return@post
            // vc53: one auto-retry, fresh WebView, ALL retryable codes
            // (110600/110620/300xxx/600xxx/200500/timeout/api-not-ready/render-gone).
            if (token == null && req.attempt == 0 && isRetryable(error)) {
                req.attempt = 1
                req.watchdog?.let { main.removeCallbacks(it) }
                try {
                    req.webView?.let { wv ->
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        wv.stopLoading(); wv.removeJavascriptInterface("TurnstileBridge")
                        wv.webViewClient = WebViewClient(); wv.destroy()
                    }
                } catch (e: Exception) { Log.d("CEIR", "t_native_destroy_err ${e.javaClass.simpleName}") }
                hideInteractive(req)
                req.webView = null
                log("t_native_retry action=${req.action} code=$error attempt=2")
                startAttempt(req)
                return@post
            }
            req.finished = true
            req.watchdog?.let { main.removeCallbacks(it) }
            // Destroy after: detach, stop, drop bridge, destroy.
            try {
                req.webView?.let { wv ->
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.stopLoading()
                    wv.removeJavascriptInterface("TurnstileBridge")
                    wv.webViewClient = WebViewClient()
                    wv.destroy()
                }
            } catch (e: Exception) {
                Log.d("CEIR", "t_native_destroy_err ${e.javaClass.simpleName}")
            }
            hideInteractive(req)
            req.webView = null
            if (active === req) active = null
            log(
                "t_native_done action=${req.action} attempt=${req.attempt + 1} ok=${token != null}" +
                    if (error != null) " code=$error" else " token_len=${token?.length ?: 0}"
            )
            req.callback(token, error)
            startNext()
        }
    }

    private inner class Bridge(private val req: Request) {
        @JavascriptInterface
        fun onToken(token: String?) {
            if (token.isNullOrBlank()) finish(req, null, "empty-token")
            else finish(req, token, null)
        }

        @JavascriptInterface
        fun onError(code: String?) {
            finish(req, null, code?.takeIf { it.isNotBlank() } ?: "error")
        }

        @JavascriptInterface
        fun onInteractive() {
            // vc54 dex: 6s onInteractiveNeeded only -> show widget dialog.
            showInteractive(req, "interactive")
        }

        @JavascriptInterface
        fun onLog(message: String?) {
            // Diagnostics markers only (script/iframe/ref counts, codes);
            // mint script never puts token/sitekey values in log lines.
            val msg = message ?: return
            if (msg.length > 2000) return
            log(msg)
        }
    }

    private fun mintScript(req: Request): String {
        return MINT_JS
            .replace("__ACTION__", JSONObject.quote(req.action))
            .replace("__SITEKEY__", JSONObject.quote(req.sitekey))
            .replace("__APPEARANCE__", JSONObject.quote(req.appearance))
            .replace("__EXECUTION__", JSONObject.quote(req.execution))
            .replace("__THEME__", JSONObject.quote(if (req.dark) "dark" else "light")) // vc55 theme follow
            .replace("__BG__", JSONObject.quote(if (req.dark) "#0A0A0B" else "#F4F7FD"))
            .replace("__TEXT__", JSONObject.quote(if (req.dark) "#FFC400" else "#B8860B"))
            .replace("__FONT_PX__", if (req.action == "verify-device" || req.action == "device-data") "13" else "15")
            .replace("__ATTEMPT__", (req.attempt + 1).toString())
    }

    companion object {
        // Dex page context: check-status (exact query/trailing form UNKNOWN).
        private const val CHECK_STATUS_URL = "https://ceir.gov.mm/check-status"
        // Safety guard only: page load + api.js poll (41x250ms) + 120s diagnostic token window (vc50).
        private const val WATCHDOG_MS = 270_000L // vc51 per attempt: api wait 120s + token 120s + margin

        // Fresh-page mint script. Dex-proven pieces kept exact:
        // api.js loading (vc45), appearance/execution (vc43, passed in),
        // 40s token timeout + 6s interactive marker (vc42/vc43),
        // diagnostics probes script_count/iframe_count/ref_same, no values.
        // vc54 dex overlay exact (smali buildInjectionScript): opaque overlay
        // built before api.js wait, widget renders inside it, page+site
        // widget covered. Phone decisions kept: 120s window, api poll 120s,
        // retry all codes (native), dialog onscreen move at 6s interactive.
        private val MINT_JS = """
(function () {
'use strict';
var ACTION = __ACTION__;
var SITEKEY = __SITEKEY__;
var THEME = __THEME__;
var BG = __BG__;
var TEXT = __TEXT__;
var ATTEMPT = __ATTEMPT__;
var done = false;
var t0 = (window.performance && performance.now) ? performance.now() : Date.now();
function mark(name, fields) {
  try {
    var now = (window.performance && performance.now) ? performance.now() : Date.now();
    var o = { marker: name, t: Math.round(now - t0), attempt: ATTEMPT };
    if (fields) for (var k in fields) o[k] = fields[k];
    TurnstileBridge.onLog('[CEIR-MARK] ' + JSON.stringify(o));
  } catch (e) {}
}
function finishToken(t) { if (done) return; done = true; try { TurnstileBridge.onToken(t); } catch (e) {} }
function finishError(code) { if (done) return; done = true; try { TurnstileBridge.onError(String(code || 'error')); } catch (e) {} }
if (window._turnstileInjectedForAction === ACTION) return;
window._turnstileInjectedForAction = ACTION;
var existingOverlay = document.getElementById('turnstile-app-overlay');
if (existingOverlay) {
    try { existingOverlay.remove(); } catch(e) {}
}
var overlay = document.createElement('div');
overlay.id = 'turnstile-app-overlay';
overlay.style.cssText = 'position:fixed;top:0;left:0;width:100vw;height:100vh;background:' + BG + ';z-index:2147483647;display:flex;flex-direction:column;align-items:center;justify-content:center;font-family:-apple-system,BlinkMacSystemFont,sans-serif;color:#F8FAFC;box-sizing:border-box;overflow:hidden;';
var widgetBox = document.createElement('div');
widgetBox.id = 'turnstile-widget-target';
widgetBox.style.cssText = 'min-height:65px;display:flex;align-items:center;justify-content:center;';
var statusText = document.createElement('div');
statusText.id = 'turnstile-status-text';
statusText.style.cssText = 'margin-top:10px;font-size:__FONT_PX__px;color:' + TEXT + ';text-align:center;';
statusText.innerText = 'Verify you are human — checkbox ပေါ်ရင် နှိပ်ပါ';
var errorPanel = document.createElement('div');
errorPanel.id = 'turnstile-error-panel';
errorPanel.style.cssText = 'display:none;margin-top:10px;padding:8px 12px;background:rgba(239,68,68,0.2);border:1px solid #EF4444;border-radius:6px;color:#FCA5A5;font-size:12px;text-align:center;';
overlay.appendChild(widgetBox);
overlay.appendChild(statusText);
overlay.appendChild(errorPanel);
if (document.body) {
    document.body.appendChild(overlay);
} else {
    document.documentElement.appendChild(overlay);
}
mark('t_native_mint_start', { action: ACTION, timeout_ms: 120000, page: 'check-status', overlay: true });
function doRender() {
    if (done) return;
    if (window._turnstileRenderedForAction === ACTION) return;
    if (typeof turnstile === 'undefined') {
        return;
    }
    var currentUrl = window.location.href || '';
    if (!currentUrl.startsWith('https://ceir.gov.mm')) {
        if (!window._turnstileRenderBlocked) {
            window._turnstileRenderBlocked = true;
            window._turnstileInjectedForAction = null;
            mark('t_render_blocked', { widget_id: ACTION });
        }
        return;
    }
    window._turnstileRenderedForAction = ACTION;
    try {
        var isDeviceData = (ACTION === 'device-data');
        mark('t_widget_render', { widget_id: ACTION, action: ACTION, appearance: isDeviceData ? 'interaction-only' : 'always', execution: isDeviceData ? 'execute' : 'render' });
        var ourWidgetId = turnstile.render('#turnstile-widget-target', {
            sitekey: SITEKEY,
            action: ACTION,
            theme: THEME,
            appearance: isDeviceData ? 'interaction-only' : 'always',
            execution: isDeviceData ? 'execute' : 'render',
            callback: function(token) {
                window._tokenResolved = true;
                mark('t_token_ok', { widget_id: ACTION, token_len: String(token || '').length });
                finishToken(token);
            },
            'error-callback': function(code) {
                var codeStr = String(code || 'unknown');
                errorPanel.style.display = 'block';
                errorPanel.innerText = 'Turnstile error ' + codeStr + ' — widget failed';
                mark('t_token_err', { widget_id: ACTION, code: codeStr });
                finishError(codeStr);
            },
            'expired-callback': function() {
                mark('t_token_expired', { widget_id: ACTION });
                try { turnstile.reset('#turnstile-widget-target'); } catch(e) {}
            },
            'timeout-callback': function() {
                mark('t_token_err', { widget_id: ACTION, code: 'timeout-callback' });
                finishError('timeout');
            }
        });
        mark('t_widget_ready', { widget_id: ACTION, ready: true });
        if (isDeviceData && typeof turnstile !== 'undefined' && turnstile.execute) {
            mark('t_execute', { widget_id: ACTION });
            try { turnstile.execute(ourWidgetId); } catch(e) {}
        }
        window._tokenResolved = false;
        setTimeout(function() {
            if (done) return;
            mark('t_interactive_check', { widget_id: ACTION, after_ms: 6000 });
            if (!window._tokenResolved) {
                try { TurnstileBridge.onInteractive(); } catch(e) {}
            }
        }, 6000);
        setTimeout(function () {
            if (done) return;
            mark('t_token_err', { widget_id: ACTION, code: 'timeout', timeout_ms: 120000 });
            finishError('timeout');
        }, 120000);
    } catch(err) {
        mark('t_token_err', { widget_id: ACTION, code: 'render-error' });
        finishError('render-error');
    }
}
if (typeof turnstile !== 'undefined') {
    doRender();
} else {
    var existing = document.querySelector('script[src*="challenges.cloudflare.com/turnstile"]');
    if (!existing) {
        var script = document.createElement('script');
        script.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
        script.async = true;
        script.onload = function() {
            doRender();
        };
        script.onerror = function() {
            mark('t_token_err', { widget_id: ACTION, code: 'api-not-ready' });
            finishError('api-not-ready');
        };
        document.head.appendChild(script);
    }
    var attempts = 0;
    var timer = setInterval(function() {
        attempts++;
        if (typeof turnstile !== 'undefined') {
            clearInterval(timer);
            doRender();
        } else if (attempts > 480) {
            clearInterval(timer);
            mark('t_token_err', { widget_id: ACTION, code: 'api-not-ready' });
            finishError('api-not-ready');
        }
    }, 250);
}
})();
""".trimIndent()
    }
}
