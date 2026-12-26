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
        var attempt = 0 // vc51: 0 first, 1 auto-retry (300010/api-not-ready only)
        var watchdog: Runnable? = null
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

    private fun finish(req: Request, token: String?, error: String?) {
        main.post {
            if (req.finished) return@post
            // vc51: one auto-retry, fresh WebView, only 300010/api-not-ready.
            if (token == null && req.attempt == 0 && (error == "300010" || error == "api-not-ready")) {
                req.attempt = 1
                req.watchdog?.let { main.removeCallbacks(it) }
                try {
                    req.webView?.let { wv ->
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        wv.stopLoading(); wv.removeJavascriptInterface("TurnstileBridge")
                        wv.webViewClient = WebViewClient(); wv.destroy()
                    }
                } catch (e: Exception) { Log.d("CEIR", "t_native_destroy_err ${e.javaClass.simpleName}") }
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
            .replace("__THEME__", JSONObject.quote("dark")) // vc48 dex: theme dark always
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
        private val MINT_JS = """
(function () {
'use strict';
var ACTION = __ACTION__;
var SITEKEY = __SITEKEY__;
var APPEARANCE = __APPEARANCE__;
var EXECUTION = __EXECUTION__;
var THEME = __THEME__;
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
function tsScriptCount() {
  try { return document.querySelectorAll('script[src*="challenges.cloudflare.com/turnstile"]').length; } catch (e) { return 0; }
}
var holder = null;
var wid = null;
mark('t_native_mint_start', { action: ACTION, timeout_ms: 120000, page: 'check-status', appearance: APPEARANCE, execution: EXECUTION });
// vc51: api.js wait up to token window (120s), dex no-double-inject guards kept.
// Field: api-not-ready at 10.5s on slow data with old 250ms x41 poll.
function ensureTurnstile(cb) {
  if (window.turnstile && window.turnstile.render) { cb(true); return; }
  if (!window._turnstileInjectedForAction && tsScriptCount() === 0) {
    window._turnstileInjectedForAction = true;
    try {
      var sc = document.createElement('script');
      sc.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
      sc.async = true;
      document.head.appendChild(sc);
    } catch (e) {}
  }
  var polls = 0;
  var iv = setInterval(function () {
    polls++;
    if (window.turnstile && window.turnstile.render) { clearInterval(iv); cb(true); }
    else if (polls > 480) { clearInterval(iv); cb(false); }
  }, 250);
}
ensureTurnstile(function (ok) {
  if (done) return;
  if (!ok) {
    mark('t_token_err', { widget_id: ACTION, code: 'api-not-ready' });
    finishError('api-not-ready');
    return;
  }
  holder = document.createElement('div');
  holder.style.cssText = 'position:fixed;top:0;left:0;width:320px;height:200px;min-height:65px;margin:0;z-index:2147483647;display:flex;align-items:center;justify-content:center;';
  holder.setAttribute('data-ext-widget', '1');
  (document.body || document.documentElement).appendChild(holder);
  mark('t_widget_render', { widget_id: ACTION, action: ACTION, appearance: APPEARANCE, execution: EXECUTION });
  try {
    wid = window.turnstile.render(holder, {
      sitekey: SITEKEY, action: ACTION,
      theme: THEME, appearance: APPEARANCE, execution: EXECUTION,
      callback: function (t) { mark('t_token_ok', { widget_id: ACTION, token_len: String(t || '').length }); finishToken(t); },
      'before-interactive-callback': function () {
        mark('t_clearance_tap', { required: false, widget_id: ACTION, note: 'turnstile-manual' });
        try { TurnstileBridge.onLog('[CEIR] turnstile interaction needed action=' + ACTION); } catch (e) {}
      },
      'after-interactive-callback': function () { try { TurnstileBridge.onLog('[CEIR] turnstile interaction done action=' + ACTION); } catch (e) {} },
      'error-callback': function (code) { mark('t_token_err', { widget_id: ACTION, code: String(code) }); finishError(code); },
      'timeout-callback': function () { mark('t_token_err', { widget_id: ACTION, code: 'timeout-callback' }); finishError('timeout'); },
      'expired-callback': function () { mark('t_token_expired', { widget_id: ACTION }); try { if (wid != null) { window.turnstile.reset(wid); if (ACTION === 'device-data') setTimeout(function () { try { window.turnstile.execute(wid); } catch (e) {} }, 300); } } catch (e) {} }
    });
  } catch (e) {
    mark('t_token_err', { widget_id: ACTION, code: 'render-error' });
    finishError('render-error');
    return;
  }
  window._turnstileRenderedForAction = true;
  mark('t_widget_ready', { widget_id: ACTION, ready: true });
  // vc51: 120s token window (field token at 75s/92s on 7A; 40s cut a working challenge).
  setTimeout(function () {
    if (done) return;
    mark('t_token_err', { widget_id: ACTION, code: 'timeout', timeout_ms: 120000 });
    finishError('timeout');
  }, 120000);
  var iv2 = setInterval(function () {
    if (done) { clearInterval(iv2); return; }
    try {
      var g = (window.turnstile && window.turnstile.getResponse && wid != null)
        ? window.turnstile.getResponse(wid) : '';
      if (g && g.length > 20) {
        mark('t_token_ok', { widget_id: ACTION, token_len: String(g).length });
        finishToken(g);
      }
    } catch (e) {}
  }, 500);
  if (ACTION === 'device-data') {
    setTimeout(function () {
      if (done) return;
      mark('t_execute', { widget_id: ACTION });
      try { window.turnstile.execute(wid); } catch (e) { finishError('execute-error'); }
    }, 300);
  }
});
})();
""".trimIndent()
    }
}
