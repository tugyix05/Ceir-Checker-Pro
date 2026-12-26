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
                "t_native_done action=${req.action} ok=${token != null}" +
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
    }

    companion object {
        // Dex page context: check-status (exact query/trailing form UNKNOWN).
        private const val CHECK_STATUS_URL = "https://ceir.gov.mm/check-status"
        // Safety guard only: page load + api.js poll (41x250ms) + 120s diagnostic token window (vc50).
        private const val WATCHDOG_MS = 150_000L // vc50 diagnostic: 120s token window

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
var done = false;
var t0 = (window.performance && performance.now) ? performance.now() : Date.now();
function mark(name, fields) {
  try {
    var now = (window.performance && performance.now) ? performance.now() : Date.now();
    var o = { marker: name, t: Math.round(now - t0), visibility: document.visibilityState || 'visible' };
    if (fields) for (var k in fields) o[k] = fields[k];
    TurnstileBridge.onLog('[CEIR-MARK] ' + JSON.stringify(o));
  } catch (e) {}
}
function finishToken(t) {
  if (done) return; done = true;
  try { TurnstileBridge.onToken(t); } catch (e) {}
}
function finishError(code) {
  if (done) return; done = true;
  try { TurnstileBridge.onError(String(code || 'error')); } catch (e) {}
}
function tsScriptCount() {
  try { return document.querySelectorAll('script[src*="challenges.cloudflare.com/turnstile"]').length; } catch (e) { return 0; }
}
var holder = null;
var wid = null;
// vc48 diagnostics only (markers/counts/state, no values). All try/catch,
// no extra render/execute/reset, no mint-path delays.
var diag = { errHook: 0, mutAdd: 0, mutRemove: 0, iframeAdd: 0, iframeRemove: 0, holderRemoved: 0, intersectFired: false,
  pmCount: 0, pmCfCount: 0, hbTicks: 0, hbMaxLag: 0, hbLast: 0, rafCount: 0, rafLast: 0 };
// vc50 diagnostics only: postMessage counts (origin exact, no data), heartbeat lag, rAF count.
try { window.addEventListener('message', function (e) { try { diag.pmCount++; if (e && e.origin === 'https://challenges.cloudflare.com') diag.pmCfCount++; } catch (x) {} }, true); } catch (e) {}
try {
  diag.hbLast = Date.now();
  setInterval(function () { try { var n = Date.now(); var lag = n - diag.hbLast - 1000; if (lag > diag.hbMaxLag) diag.hbMaxLag = lag; diag.hbLast = n; diag.hbTicks++; } catch (x) {} }, 1000);
  var rafLoop = function () { try { diag.rafCount++; if (!done) requestAnimationFrame(rafLoop); } catch (x) {} };
  requestAnimationFrame(rafLoop);
} catch (e) {}
function diagClean(m) {
  try { return String(m || '').replace(/0x[0-9A-Za-z_-]+/g, '0x...').replace(/[0-9]{6,}/g, '#').slice(0, 200); } catch (e) { return ''; }
}
try {
  var prevOnError = window.onerror;
  window.onerror = function (msg, src, line) {
    try { if (diag.errHook < 5) { diag.errHook++; mark('t_diag_error', { kind: 'onerror', msg: diagClean(msg), line: line || 0 }); } } catch (e) {}
    if (prevOnError) return prevOnError.apply(this, arguments);
    return false;
  };
  var prevConsoleError = console.error;
  console.error = function () {
    try { if (diag.errHook < 5) { diag.errHook++; mark('t_diag_error', { kind: 'console', msg: diagClean(Array.prototype.join.call(arguments, ' ')) }); } } catch (e) {}
    return prevConsoleError.apply(console, arguments);
  };
} catch (e) {}
function tsProbe(phase) {
  try {
    var ifr = holder ? holder.querySelectorAll('iframe').length : 0;
    var f = { widget_id: ACTION, phase: phase, script_count: tsScriptCount(), iframe_count: ifr,
      ref_same: !!(window.__tsRef && window.turnstile === window.__tsRef),
      doc_iframes: document.querySelectorAll('iframe').length,
      vis_state: document.visibilityState || '', doc_hidden: !!document.hidden,
      holder_connected: !!(holder && holder.isConnected),
      holder_children: holder ? holder.childNodes.length : -1,
      holder_html_len: holder ? holder.innerHTML.length : -1,
      shadow_root: !!(holder && holder.shadowRoot),
      mut_add: diag.mutAdd, mut_remove: diag.mutRemove,
      iframe_add: diag.iframeAdd, iframe_remove: diag.iframeRemove,
      holder_removed: diag.holderRemoved, intersect_fired: diag.intersectFired,
      timeout_ms: 120000, pm_count: diag.pmCount, pm_cf_count: diag.pmCfCount,
      hb_ticks: diag.hbTicks, hb_max_lag: diag.hbMaxLag, raf_count: diag.rafCount,
      hw_concurrency: (navigator.hardwareConcurrency || 0),
      device_memory: (navigator.deviceMemory || 0),
      has_focus: !!(document.hasFocus && document.hasFocus()),
      active_tag: (document.activeElement && document.activeElement.tagName) || '' };
    try {
      if (holder) {
        var r = holder.getBoundingClientRect();
        f.rect_w = Math.round(r.width); f.rect_h = Math.round(r.height);
        f.rect_x = Math.round(r.x); f.rect_y = Math.round(r.y);
        var cs = window.getComputedStyle(holder);
        f.css_display = cs.display; f.css_visibility = cs.visibility; f.css_opacity = cs.opacity;
      }
    } catch (e) {}
    try {
      var ents = performance.getEntriesByType('resource').filter(function (en) { return en.name.indexOf('challenges.cloudflare.com') >= 0; });
      f.cf_req_count = ents.length;
      f.cf_last_dur = ents.length ? Math.round(ents[ents.length - 1].duration) : -1;
      var byInit = {};
      ents.forEach(function (en) { byInit[en.initiatorType || '?'] = (byInit[en.initiatorType || '?'] || 0) + 1; });
      f.cf_initiators = JSON.stringify(byInit).slice(0, 120);
      f.cf_entries = ents.slice(0, 8).map(function (en) {
        var seg = '';
        try { seg = new URL(en.name).pathname.split('/').filter(Boolean)[0] || ''; } catch (x) {}
        return seg.slice(0, 24) + '@' + Math.round(en.startTime) + '+' + Math.round(en.duration) + ':' + (en.initiatorType || '?').slice(0, 10);
      }).join(',').slice(0, 320);
    } catch (e) {}
    try {
      if (window.turnstile && wid != null) {
        var g = window.turnstile.getResponse(wid);
        f.getresp_type = typeof g; f.getresp_len = g ? String(g).length : 0;
        if (window.turnstile.isExpired) f.is_expired = !!window.turnstile.isExpired(wid);
      } else { f.getresp_type = 'no-widget'; f.getresp_len = 0; }
    } catch (e) { f.getresp_type = 'throws'; f.getresp_err = (e && e.name) || 'Error'; }
    mark('t_ts_probe', f);
  } catch (e) {}
}
function diagObservers() {
  try {
    var io = new IntersectionObserver(function (entries) {
      try {
        diag.intersectFired = true;
        var en = entries[entries.length - 1];
        mark('t_diag_intersect', { widget_id: ACTION, is_intersecting: !!en.isIntersecting, ratio: Math.round(en.intersectionRatio * 100) / 100 });
      } catch (e) {}
    }, { threshold: [0, 0.01, 0.5, 1] });
    io.observe(holder);
    setTimeout(function () { if (!diag.intersectFired) mark('t_diag_intersect_none', { widget_id: ACTION, by_ms: 5000 }); }, 5000);
  } catch (e) { mark('t_diag_intersect_err', { widget_id: ACTION }); }
  try {
    var mo = new MutationObserver(function (muts) {
      try {
        muts.forEach(function (m) {
          m.addedNodes.forEach(function (n) {
            diag.mutAdd++;
            if (n.tagName === 'IFRAME') { diag.iframeAdd++; mark('t_diag_iframe_add', { widget_id: ACTION, count: diag.iframeAdd }); }
            else if (diag.mutAdd <= 5) mark('t_diag_mut_add', { widget_id: ACTION, tag: n.tagName || 'text', count: diag.mutAdd });
          });
          m.removedNodes.forEach(function (n) {
            diag.mutRemove++;
            if (n === holder) { diag.holderRemoved++; mark('t_diag_holder_removed', { widget_id: ACTION, count: diag.holderRemoved }); }
            if (n.tagName === 'IFRAME') { diag.iframeRemove++; mark('t_diag_iframe_remove', { widget_id: ACTION, count: diag.iframeRemove }); }
            else if (diag.mutRemove <= 5) mark('t_diag_mut_remove', { widget_id: ACTION, tag: n.tagName || 'text', count: diag.mutRemove });
          });
        });
      } catch (e) {}
    });
    mo.observe(holder, { childList: true, subtree: true });
    if (document.body) mo.observe(document.body, { childList: true });
  } catch (e) { mark('t_diag_mut_err', { widget_id: ACTION }); }
}
mark('t_native_mint_start', { action: ACTION, timeout_ms: 120000, diag_window: 'vc50-120s', page: 'check-status', appearance: APPEARANCE, execution: EXECUTION, challenge_title: /just a moment|attention required/i.test(String(document.title || '')) });
tsProbe('start');
// vc45 dex exact api.js loading: if window.turnstile exists, no inject.
// If a Turnstile script tag already exists, no inject; poll 250ms x41.
// Inject api.js?render=explicit once only when no tag exists.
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
    else if (polls > 41) { clearInterval(iv); cb(false); }
  }, 250);
}
ensureTurnstile(function (ok) {
  if (done) return;
  if (!ok) {
    mark('t_token_err', { widget_id: ACTION, code: 'api-not-ready' });
    tsProbe('end');
    finishError('api-not-ready');
    return;
  }
  holder = document.createElement('div');
  holder.style.cssText = 'position:fixed;top:0;left:0;width:320px;height:200px;min-height:65px;margin:0;z-index:2147483647;display:flex;align-items:center;justify-content:center;';
  holder.setAttribute('data-ext-widget', '1');
  (document.body || document.documentElement).appendChild(holder);
  mark('t_widget_render', { widget_id: ACTION, action: ACTION, creator: 'native-fresh', rect_w: 320, rect_h: 200, appearance: APPEARANCE, execution: EXECUTION, sitekey_src: 'per-action' });
  diagObservers();
  mark('t_diag_render_vis', { widget_id: ACTION, vis_state: document.visibilityState || '', doc_hidden: !!document.hidden, theme: THEME, size_unset: true });
  try {
    wid = window.turnstile.render(holder, {
      sitekey: SITEKEY, action: ACTION,
      theme: THEME, appearance: APPEARANCE, execution: EXECUTION,
      callback: function (t) { mark('t_token_ok', { widget_id: ACTION, token_len: String(t || '').length }); finishToken(t); },
      'before-interactive-callback': function () {
        // Dex interactive dialog UNKNOWN (missing class): marker only, no invented dialog.
        mark('t_clearance_tap', { required: false, widget_id: ACTION, note: 'turnstile-manual' });
        try { TurnstileBridge.onLog('[CEIR] turnstile interaction needed action=' + ACTION); } catch (e) {}
      },
      'after-interactive-callback': function () { try { TurnstileBridge.onLog('[CEIR] turnstile interaction done action=' + ACTION); } catch (e) {} },
      'error-callback': function (code) { mark('t_token_err', { widget_id: ACTION, code: String(code) }); tsProbe('end'); finishError(code); },
      'timeout-callback': function () { mark('t_token_err', { widget_id: ACTION, code: 'timeout-callback' }); tsProbe('end'); finishError('timeout'); },
      'expired-callback': function () { mark('t_token_expired', { widget_id: ACTION }); try { if (wid != null) { window.turnstile.reset(wid); if (ACTION === 'device-data') setTimeout(function () { try { window.turnstile.execute(wid); } catch (e) {} }, 300); } } catch (e) {} }
    });
  } catch (e) {
    mark('t_token_err', { widget_id: ACTION, code: 'render-error' });
    tsProbe('end');
    finishError('render-error');
    return;
  }
  window._turnstileRenderedForAction = true;
  try { window.__tsRef = window.turnstile; } catch (e) {}
  tsProbe('render');
  [1500, 3500, 8000, 15000, 30000, 60000, 90000].forEach(function (ms) { setTimeout(function () { if (!done) tsProbe('probe' + ms); }, ms); });
  mark('t_widget_ready', { widget_id: ACTION, ready: true });
  setTimeout(function () { try { var ifr = holder.querySelector('iframe'); var hr = holder.getBoundingClientRect(); var ir = ifr ? ifr.getBoundingClientRect() : null; var cm = String(navigator.userAgent || '').match(/Chrome\/(\d+)/); mark('t_webview', { widget_id: ACTION, chrome_major: cm ? parseInt(cm[1], 10) : 0, holder_w: Math.round(hr.width), holder_h: Math.round(hr.height), iframe_present: !!ifr, iframe_w: ir ? Math.round(ir.width) : 0, iframe_h: ir ? Math.round(ir.height) : 0 }); } catch (e) {} }, 1000);
  // vc50 diagnostic-only: 120s token window (dex duration UNKNOWN), one attempt.
  setTimeout(function () {
    if (done) return;
    mark('t_token_err', { widget_id: ACTION, code: 'timeout', timeout_ms: 120000 });
    tsProbe('end');
    finishError('timeout');
  }, 120000);
  setTimeout(function () { if (!done) mark('t_6s_no_token', { widget_id: ACTION, interactive_check: true }); }, 6000);
  // Poll getResponse: catches a token whose callback never fired.
  var iv2 = setInterval(function () {
    if (done) { clearInterval(iv2); return; }
    try {
      var g = (window.turnstile && window.turnstile.getResponse && wid != null)
        ? window.turnstile.getResponse(wid) : '';
      if (g && g.length > 20) {
        try { TurnstileBridge.onLog('[CEIR] token-poll-hit action=' + ACTION); } catch (e) {}
        mark('t_token_ok', { widget_id: ACTION, token_len: String(g).length });
        finishToken(g);
      }
    } catch (e) {}
  }, 500);
  if (ACTION === 'device-data') {
    setTimeout(function () {
      if (done) return;
      mark('t_execute', { widget_id: ACTION, attempt: 1 });
      try { window.turnstile.execute(wid); } catch (e) { finishError('execute-error'); }
    }, 300);
  }
});
})();
""".trimIndent()
    }
}
