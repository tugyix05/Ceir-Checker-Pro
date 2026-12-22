// ============================================================
// CEIR Checker App — content.js (v106b-based, headless)
// Turnstile per-action tokens → CEIR API → result HTML overlay
// Bridge: Android.onResult / onError / onProgress / copyText / goBack / nativeApi
// ============================================================
(function () {
'use strict';
(function () {
  var origLog = console.log;
  console.log = function () {
    var msg = Array.prototype.join.call(arguments, ' ');
    try { if (typeof Android !== 'undefined' && Android.onLog) Android.onLog(msg); } catch (e) {}
    return origLog.apply(console, arguments);
  };
})();

var API_BASE = 'https://ceir.gov.mm';
// CEIR PANEL markers (JSON lines, never IMEI/token value)
var __markT0 = null;
function mark(name, fields) {
  try {
    var now = (window.performance && performance.now) ? performance.now() : Date.now();
    if (__markT0 == null) __markT0 = now;
    var o = { marker: name, t: Math.round(now - __markT0), visibility: document.visibilityState || 'visible' };
    if (fields) for (var k in fields) o[k] = fields[k];
    console.log('[CEIR-MARK] ' + JSON.stringify(o));
  } catch (e) {}
}
function setChip(id, text, ok) {
  try { var el = document.getElementById(id); if (el) { el.textContent = text; el.style.color = ok ? '#137333' : '#8A6100'; } } catch (e) {}
  try { if (typeof Android !== 'undefined' && Android.onPanelState) Android.onPanelState(id, text, !!ok); } catch (e) {}
}

var TS_ACTIONS = {
  'VerifyNonInteractive': 'verify-device',
  'IMEI/Verify': 'verify-imei',
  'personal-device-info': 'device-data',
  'same-device': 'same-device',
  'RegistrationRequest': 'register-request',
  'phub/payment-check-result': 'payment-result',
  'phub/payment': 'payment-hub',
  'request/applicant': 'applicant',
  'imei-unpaid-request': 'check-unpaid',
  'backoffice/tax-region': 'tax-office-state-list',
  'backoffice/tax-office': 'tax-office-list',
    'Filters/document-type': 'document-type-list',
  'declaration-file': 'update-evidence'
};
function actionForEndpoint(path) {
  // longest key wins: 'VerifyNonInteractive' must beat 'IMEI/Verify' on the VNI path
  var best = null, bestLen = -1;
  for (var k in TS_ACTIONS) {
    if (path.indexOf(k) !== -1 && k.length > bestLen) { best = TS_ACTIONS[k]; bestLen = k.length; }
  }
  return best || 'verify-device';
}

// ---------------- sitekey discovery ----------------
// CEIR uses a DIFFERENT Turnstile sitekey per action (verified live 2026-09-30
// via turnstile.render hook on PC Chrome):
//   verify-imei -> key captured 2026-09-30 (console [TS-CAPTURED])
//   device-data -> 0x4AAAAAADmoQuDsFEizt-Hn (captured 2026-09-28, re-verified 2026-09-30)
// A token minted under the wrong action's key is rejected with "Captcha failed".
var SITEKEYS = {
  'verify-imei': '0x4AAAAAADmotCU2bSBwXlRk',
  'device-data': '0x4AAAAAADmoQuDsFEizt-Hn'
};
var DEFAULT_SITEKEY = SITEKEYS['device-data'];
// live keys captured from the site's own renders, keyed by action
var HOOKED_KEYS = {};
function hookTurnstile() {
  try {
    var tries = 0;
    var iv = setInterval(function () {
      tries++;
      if (window.turnstile && window.turnstile.render && !window.turnstile.__ceir_hooked) {
        var origRender = window.turnstile.render;
        window.turnstile.__ceir_hooked = true;
        window.turnstile.render = function (el, opts) {
          try {
            if (opts && opts.sitekey) {
              var ha = String(opts.action || '_any');
              HOOKED_KEYS[ha] = String(opts.sitekey);
            }
          } catch (e) {}
          return origRender.call(window.turnstile, el, opts);
        };
      }
      if (tries > 100) clearInterval(iv);
    }, 300);
  } catch (e) {}
}
function findSitekeySync() {
  try {
    var scripts = document.querySelectorAll('script');
    for (var i = 0; i < scripts.length; i++) {
      var t = scripts[i].textContent || '';
      var m = t.match(/0x4AAAA[A-Za-z0-9_-]{10,}/);
      if (m) return m[0];
      var s = scripts[i].src || '';
      var m2 = s.match(/0x4AAAA[A-Za-z0-9_-]{10,}/);
      if (m2) return m2[0];
    }
  } catch (e) {}
  try {
    var h = document.documentElement.innerHTML || '';
    var m3 = h.match(/0x4AAAA[A-Za-z0-9_-]{10,}/);
    if (m3) return m3[0];
  } catch (e) {}
  return null;
}
function findSitekeyAsync(action) {
  // 1) live key captured from the site's own render for this exact action — always correct
  var hk = (action && HOOKED_KEYS[action]) || null;
  if (hk) {
    console.log('[CEIR] sitekey src=hooked:' + action + ' key=' + String(hk).slice(0, 12) + '...');
    return Promise.resolve(hk);
  }
  // 2) verified per-action key (captured live 2026-09-30; device-data re-verified same day)
  var hc = (action && SITEKEYS[action]) || DEFAULT_SITEKEY;
  if (hc) {
    console.log('[CEIR] sitekey src=hardcoded:' + (action || '?') + ' key=' + String(hc).slice(0, 12) + '...');
    return Promise.resolve(hc);
  }
  // 3) last resort: page scan / chunk scan (single key, cannot be attributed per-action)
  var k = findSitekeySync();
  if (k) {
    console.log('[CEIR] sitekey src=page-scan key=' + String(k).slice(0, 12) + '...');
    return Promise.resolve(k);
  }
  // sitekey may live inside external Angular chunks: fetch same-origin scripts and scan
  var urls = [];
  try {
    var scripts = document.querySelectorAll('script[src]');
    for (var i = 0; i < scripts.length; i++) {
      var src = scripts[i].src || '';
      if (src.indexOf(location.origin) === 0 && urls.indexOf(src) === -1) urls.push(src);
    }
  } catch (e) {}
  var chain = Promise.resolve(null);
  urls.forEach(function (u) {
    chain = chain.then(function (found) {
      if (found) return found;
      return fetch(u).then(function (r) { return r.text(); }).then(function (t) {
        var m = t.match(/0x4AAAA[A-Za-z0-9_-]{10,}/);
        return m ? m[0] : null;
      }).catch(function () { return null; });
    });
  });
  return chain.then(function (found) {
    if (found) {
      console.log('[CEIR] sitekey src=chunk-fetch key=' + String(found).slice(0, 12) + '...');
      return found;
    }
    console.log('[CEIR] sitekey src=NONE');
    return null;
  });
}
function waitTurnstile(timeoutMs) {
  return new Promise(function (resolve) {
    var t0 = Date.now();
    var iv = setInterval(function () {
      if (window.turnstile && window.turnstile.render) { clearInterval(iv); resolve(true); }
      else if (Date.now() - t0 > timeoutMs) { clearInterval(iv); resolve(false); }
    }, 400);
  });
}
// Mobile: the site loads Turnstile late (or never). Inject api.js ourselves.
var TS_API_URL = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
var tsApiInjected = false;
function injectTurnstileApi() {
  return new Promise(function (resolve) {
    if (window.turnstile && window.turnstile.render) { resolve(true); return; }
    if (tsApiInjected) { resolve(!!(window.turnstile && window.turnstile.render)); return; }
    tsApiInjected = true;
    var done = false;
    function fin(v) { if (!done) { done = true; resolve(v); } }
    try {
      var s = document.createElement('script');
      s.src = TS_API_URL;
      s.async = true;
      s.onload = function () { fin(true); };
      s.onerror = function () { fin(false); };
      document.head.appendChild(s);
      setTimeout(function () { fin(!!(window.turnstile && window.turnstile.render)); }, 25000);
    } catch (e) { fin(false); }
  });
}
function ensureTurnstile() {
  // v2 (2026-09-30, fix B): inject immediately — don't burn 8s waiting for the
  // site's own script on mobile. injectTurnstileApi is idempotent; if the site
  // loads its copy later it just re-defines the same API (harmless).
  try { progress('Turnstile loading...'); } catch (e) {}
  try { setLoadMsg('Turnstile loading...'); } catch (e) {}
  console.log('[CEIR] stage: turnstile-inject');
  return injectTurnstileApi().then(function () {
    return waitTurnstile(25000);
  }).then(function (ok) {
    console.log('[CEIR] stage: turnstile-ready=' + ok);
    return ok;
  });
}

// ---------------- widgets & tokens ----------------
// Widgets are keyed action#slot so parallel calls (e.g. the 2 IMEI Verifies)
// each own a widget + pending slot and can mint tokens concurrently.
// The sitekey still depends on the ACTION only — never the slot — so the
// per-action key fix (2026-09-30) is untouched.
var tsWidgets = {};
var tsHolders = {};
var tsPendingByKey = {};
var tsExtendByKey = {};
var tsHealRefresh = {};
var tokenQueue = Promise.resolve();

function wkey(action, slot) { return action + '#' + (slot || 0); }
// Extension-port (2026-11-21, token-timeout fix): forget a wedged widget so
// the next mint re-renders fresh. Holder is removed too — a stale holder
// would otherwise keep the old widget's DOM on the page.
function forgetWidgetSlot(action, slot) {
  var k = wkey(action, slot);
  try {
    var wid = tsWidgets[k];
    if (wid != null && window.turnstile && window.turnstile.remove) {
      try { window.turnstile.remove(wid); } catch (e) {}
    }
  } catch (e) {}
  try {
    var h = tsHolders[k];
    if (h && h.parentNode) h.parentNode.removeChild(h);
  } catch (e) {}
  delete tsWidgets[k];
  delete tsHolders[k];
  tsPendingByKey[k] = null;
}
// Extension-port: the key that produced repeated token timeouts is suspect.
// Drop the hooked key for this action and mark the slot for a fresh-hook
// wait on re-render — the next find falls back to the verified hardcoded
// per-action key if no fresh hook arrives.
function healWidgetSlot(action, slot) {
  try {
    console.log('[CEIR] stage: self-heal ' + wkey(action, slot));
    if (HOOKED_KEYS[action]) delete HOOKED_KEYS[action];
    forgetWidgetSlot(action, slot);
    tsHealRefresh[wkey(action, slot)] = true;
  } catch (e) {}
}
function waitHookedKey(action, ms) {
  return new Promise(function (resolve) {
    var t0 = Date.now();
    var iv = setInterval(function () {
      if (HOOKED_KEYS[action]) { clearInterval(iv); resolve(true); }
      else if (Date.now() - t0 > ms) { clearInterval(iv); resolve(false); }
    }, 500);
  });
}
function ensureWidgetSlot(action, slot) {
  var k = wkey(action, slot);
  return new Promise(function (resolve) {
    if (tsWidgets[k] != null) { resolve(true); return; }
    // After a self-heal, give the site up to 5s to render a fresh hooked
    // key before falling back to findSitekeyAsync (hardcoded per-action).
    var start = tsHealRefresh[k]
      ? waitHookedKey(action, 5000).then(function () { tsHealRefresh[k] = false; })
      : Promise.resolve();
    start.then(function () { return findSitekeyAsync(action); }).then(function (key) {
      if (!key) { resolve(false); return; }
      // PANEL: one visible widget at a time, full size, inside the panel.
      for (var ok2 in tsWidgets) { if (ok2 !== k) { var p2 = ok2.split('#'); forgetWidgetSlot(p2[0], parseInt(p2[1] || '0', 10)); } }
      var slotEl = document.getElementById('cxr-ts-slot');
      if (!slotEl) { showLoading('Checking IMEI...'); slotEl = document.getElementById('cxr-ts-slot'); }
      var holder = document.createElement('div');
      holder.style.cssText = 'width:300px;height:65px;margin:10px auto;';
      holder.setAttribute('data-ext-widget', '1');
      (slotEl || document.body).appendChild(holder);
      mark('t_widget_render', { widget_id: k, action: action, creator: 'panel', rect_w: 300, rect_h: 65, appearance: 'always', sitekey_src: 'per-action' });
      console.log('[CEIR] marker holder-created action=' + action + ' slot=' + slot + ' rect=' + holder.getBoundingClientRect().width + 'x' + holder.getBoundingClientRect().height);
      tsHolders[k] = holder;
      try {
        var wid = window.turnstile.render(holder, {
          sitekey: key, action: action,
          theme: 'auto', appearance: 'always', execution: 'execute', size: 'normal',
          callback: function (t) { mark('t_token_ok', { widget_id: k, token_len: String(t||'').length }); setChip('cxr-chip-ts', '✓ Turnstile', true); var r = tsPendingByKey[k]; tsPendingByKey[k] = null; if (r) r(t); },
          'before-interactive-callback': function () {
            console.log('[CEIR] turnstile interaction needed action=' + action + ' slot=' + slot);
            mark('t_clearance_tap', { required: false, widget_id: k, note: 'turnstile-manual' });
            try { setLoadMsg('အပေါ်က checkbox ကို နှိပ်ပေးပါ'); progress('Turnstile နှိပ်ပေးပါ'); setChip('cxr-chip-ts', 'Turnstile နှိပ်ပေးပါ', false); } catch (e) {}
            if (tsExtendByKey[k]) tsExtendByKey[k]();
          },
          'after-interactive-callback': function () { console.log('[CEIR] turnstile interaction done action=' + action); try { progress('Verifying IMEI(s)...'); } catch (e) {} },
          'error-callback': function (code) { mark('t_token_err', { widget_id: k, code: String(code) }); var r = tsPendingByKey[k]; tsPendingByKey[k] = null; if (r) r(null); },
          'expired-callback': function () { console.log('[CEIR] turnstile expired action=' + action); }
        });
        tsWidgets[k] = wid;
        mark('t_widget_ready', { widget_id: k, ready: true });
        console.log('[CEIR] marker widget-rendered action=' + action + ' slot=' + slot + ' wid=' + wid);
        resolve(true);
      } catch (e) { console.log('[CEIR] marker render-error action=' + action + ' err=' + ((e&&e.message)||e)); resolve(false); }
    });
  });
}
function tokenForSlot(action, slot) {
  var k = wkey(action, slot);
  return new Promise(function (resolve, reject) {
    var wid = tsWidgets[k];
    if (wid == null) { reject(new Error('no widget')); return; }
    var done = false;
    var to = null;
    function armTimeout(ms) {
      if (to) clearTimeout(to);
      to = setTimeout(function () {
        try { window.turnstile.reset(wid); } catch (e) {}
        mark('t_token_err', { widget_id: k, code: 'timeout' }); finish(null, new Error('token timeout (' + k + ')'));
      }, ms);
    }
    armTimeout(25000);
    tsExtendByKey[k] = function () { armTimeout(120000); };
    // Extension-port: poll getResponse() — catches a token whose callback
    // never fired (the exact token-timeout symptom, 2026-11-21).
    var iv = setInterval(function () {
      if (done) return;
      try {
        var g = (window.turnstile && window.turnstile.getResponse)
          ? window.turnstile.getResponse(wid) : '';
        if (g && g.length > 20) {
          console.log('[CEIR] token-poll-hit action=' + action + ' slot=' + slot);
          finish(g);
        }
      } catch (e) {}
    }, 500);
    function finish(t, err) {
      if (done) return; done = true; clearTimeout(to); clearInterval(iv); tsExtendByKey[k] = null;
      tsPendingByKey[k] = null;
      if (err) reject(err); else resolve(t);
    }
    tsPendingByKey[k] = function (t) {
      if (t) finish(t); else finish(null, new Error('turnstile error'));
    };
    setTimeout(function () {
      if (done) return;
      try { window.turnstile.reset(wid); } catch (e) {}
      setTimeout(function () {
        if (done) return;
        mark('t_execute', { widget_id: k, attempt: 1 });
        try { window.turnstile.execute(wid); } catch (e) { console.log('[CEIR] marker execute-error ' + ((e&&e.message)||e)); finish(null, e); }
      }, 300);
    }, 100);
  });
}
function freshTokenSlot(action, slot) {
  // Direct (unqueued): safe because each slot owns its widget + pending slot.
  return ensureWidgetSlot(action, slot).then(function (ok) {
    if (!ok) throw new Error('widget မရ (' + wkey(action, slot) + ')');
    return tokenForSlot(action, slot);
  });
}
function freshTokenQueued(action) {
  // Serialized path, kept for retries / single-shot calls (slot 0).
  var p = tokenQueue.then(function () { return freshTokenSlot(action, 0); });
  tokenQueue = p.catch(function () {});
  return p;
}
function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
// Phase 1: exponential backoff + jitter (attempt is 1-based): 800, 1600, 3200ms + 0..400ms
function backoffMs(attempt) {
  return Math.floor(800 * Math.pow(2, attempt - 1) + Math.random() * 400);
}

// CEIR API over the native OkHttp bridge (separate TLS stack from WebView,
// browser-like headers, Chrome-like UA without "; wv").
// The fresh single-use Turnstile token is still solved here per call and passed
// as an argument — it is never logged. Returns the same shape apiCall expects.
function nativeApiCall(method, path, token, body) {
  // PANEL FIX: verify from INSIDE the WebView (same-origin fetch,
  // credentials included) so the cf_clearance cookie issued to this
  // WebView session is attached by the browser itself. The old native
  // OkHttp replay got 403 "Just a moment" (field 2026-12-21).
  var cookiePresent = false;
  try { cookiePresent = !!(typeof Android !== 'undefined' && Android.cookiePresent && Android.cookiePresent()); } catch (e) {}
  mark('t_verify_start', { sent_by: 'panel-webview', endpoint: path, ts_action: actionForEndpoint(path), cookie_present: cookiePresent });
  var sep = path.indexOf('?') !== -1 ? '&' : '?';
  var url = API_BASE + path + sep + 'altchaData=' + encodeURIComponent(token);
  return fetch(url, {
    method: method,
    credentials: 'include',
    headers: { 'Content-Type': 'application/json', 'Accept': 'application/json, text/plain, */*' },
    body: method === 'POST' ? JSON.stringify(body || []) : undefined
  }).then(function (r) {
    return r.text().then(function (text) {
      mark(r.ok ? 't_verify_ok' : 't_verify_err', { sent_by: 'panel-webview', status: r.status, endpoint: path, ts_action: actionForEndpoint(path), cookie_present: cookiePresent });
      console.log('[CEIR] marker api-response path=' + path + ' status=' + r.status + ' cookie_present=' + cookiePresent);
      return { status: r.status, ok: r.ok, statusText: '', text: text || '', path: path };
    });
  }).catch(function (e) {
    mark('t_verify_err', { sent_by: 'panel-webview', status: 0, endpoint: path, ts_action: actionForEndpoint(path), cookie_present: cookiePresent });
    return { status: 0, ok: false, statusText: 'fetch error', text: 'fetch failed: ' + ((e && e.message) || e), path: path };
  });
}

function apiCall(method, path, body, preTokenP) {
  var act = actionForEndpoint(path);
  function attempt(n) {
    // preTokenP: a token minted in parallel earlier (fix D). If it failed,
    // fall back to a queued mint. Retries always mint fresh via the queue.
    var tokP = (n === 1 && preTokenP)
      ? preTokenP.then(function (t) { return t ? t : freshTokenQueued(act); })
      : freshTokenQueued(act);
    return tokP.then(function (token) {
      if (!token) throw new Error('token empty (' + act + ')');
      console.log('[CEIR] token ok action=' + act + ' len=' + String(token).length);
      return nativeApiCall(method, path, token, body);
    }, function (te) {
      // Extension-port: a token failure (timeout/empty/widget) is retried
      // like a captcha failure — previously it killed the whole check.
      // Heal (forget widget + drop hooked key) before the final attempt.
      var msg = ((te && te.message) || te);
      if (n < 3) {
        console.log('[CEIR] stage: api-token-retry action=' + act + ' n=' + n + ' err=' + msg);
        if (n === 2) { try { healWidgetSlot(act, 0); } catch (e) {} }
        return sleep(backoffMs(n)).then(function () { return attempt(n + 1); });
      }
      throw new Error('token fail (' + act + '): ' + msg);
    }).then(function (res) {
      // Phase 1: 3 attempts, exponential backoff + jitter
      if (/captcha failed/i.test(res.text) && n < 3) return sleep(backoffMs(n)).then(function () { return attempt(n + 1); });
      return res;
    });
  }
  return attempt(1);
}
function apiJSON(method, path, body, preTokenP) {
  return apiCall(method, path, body, preTokenP).then(function (r) {
    var j = null;
    try { j = JSON.parse(r.text); } catch (e) {}
    r.json = j;
    return r;
  });
}

// ---------------- TAC ----------------
// Fix E (2026-09-30): tac.json (13MB) is parsed ONCE natively in MainActivity
// and served via the Android.tacLookup(imei) bridge — no more 13MB
// evaluateJavascript injection on every check.
function tacLookup(imei) {
  try {
    if (typeof Android !== 'undefined' && Android.tacLookup) {
      var j = JSON.parse(Android.tacLookup(String(imei || '')));
      if (j && (j.brand || j.model)) return { brand: j.brand || '', model: j.model || '' };
    }
  } catch (e) {
    console.log('[CEIR] tacLookup bridge failed: ' + ((e && e.message) || e));
  }
  return null;
}

// ---------------- helpers ----------------
function esc(s) {
  return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}
function badge(txt, color) {
  return '<span class="cbadge cb-' + color + '">' + esc(txt) + '</span>';
}
// CEIR paymentState values (verified live 2026-09-30):
//   paid device  → "ACCUMULATION" (NOT "PAID"), canPay=false
//   unpaid device → "UNPAID", canPay=true
function paidStateOf(ps) {
  var s = String(ps || '').toLowerCase();
  if (s.indexOf('accumulation') !== -1) return 'paid';
  if (s.indexOf('paid') !== -1 && s.indexOf('unpaid') === -1 && s.indexOf('not') === -1) return 'paid';
  if (s.indexOf('unpaid') !== -1) return 'unpaid';
  return 'unknown';
}
function payBadge(ps) {
  var st = paidStateOf(ps);
  if (st === 'paid') return badge('✓ Paid', 'green');
  if (st === 'unpaid') return badge('✗ Unpaid', 'red');
  return badge(String(ps || '?'), 'blue'); // unknown → show raw value, never mislabel
}
function blockBadge(bs) {
  var s = String(bs || '').toLowerCase();
  if (s.indexOf('unblock') !== -1 || s.indexOf('allow') !== -1) return badge('✓ Allowed', 'green');
  return badge('✗ Blocked', 'red');
}
function isPaidResult(r) {
  // Paid-status ground truth is paymentState from single IMEI/Verify.
  // Paid devices return "ACCUMULATION" (verified 2026-09-30), not "PAID".
  // blockState UNBLOCKED alone must NOT classify as paid.
  return paidStateOf(r.paymentState) === 'paid';
}
// ---------------- Verify 403 diagnostics (instrumentation only; no behavior change) ----------------
// path carries NO query string: the Turnstile token is single-use and must never be logged.
// Cookie NAMES only, never values.
function buildVerifyDiag(r) {
  var lines = ['=== CEIR Verify Diagnostics ==='];
  try { lines.push('time: ' + new Date().toISOString()); } catch (e) {}
  lines.push('status: ' + r.status + ' ' + (r.statusText || ''));
  lines.push('path: ' + (r.path || ''));
  var cf = 'unknown';
  try {
    cf = (typeof Android !== 'undefined' && Android.cookiePresent && Android.cookiePresent()) ? 'yes' : 'no';
  } catch (e) {}
  lines.push('cf_clearance cookie: ' + cf);
  try { lines.push('userAgent: ' + navigator.userAgent); } catch (e) {}
  var body = '';
  try { body = String(r.text || '').slice(0, 1500); } catch (e) {}
  lines.push('body (' + body.length + ' chars):');
  lines.push(body);
  return lines.join('\n');
}

// Single IMEI/Verify per IMEI is the paid-status ground truth
// (VerifyNonInteractive misreports paid state for some devices).
// v2 (2026-09-30, fix C): IMEIs verify IN PARALLEL — each gets its own widget
// slot ('verify-imei#0', 'verify-imei#1') so token minting overlaps instead of
// running strictly one-after-another.
function verifyOne(imei, idx, attemptNo) {
  return freshTokenSlot('verify-device', idx).then(function (token) {
    if (!token) throw new Error('token empty (verify-device#' + idx + ')');
    console.log('[CEIR] token ok action=verify-device slot=' + idx + ' len=' + String(token).length);
    return nativeApiCall('POST', '/openapi/API/IMEI/VerifyNonInteractive', token, [String(imei)]);
  }).then(function (r) {
    // Phase 1: 3 attempts, exponential backoff + jitter
    if (/captcha failed/i.test(r.text) && attemptNo < 3) {
      console.log('[CEIR] stage: verify-retry idx=' + idx + ' n=' + attemptNo);
      return sleep(backoffMs(attemptNo)).then(function () { return verifyOne(imei, idx, attemptNo + 1); });
    }
    if (!r.ok) {
      var t = '';
      try { t = String(r.text || '').slice(0, 100); } catch (e) {}
      var err = new Error(r.status === 403 ? 'API 403 — clearance/Turnstile စစ်ပါ' : 'API ' + r.status);
      try { err.diagText = buildVerifyDiag(r); } catch (e) {}
      throw err;
    }
    var data = null;
    try { data = JSON.parse(r.text); } catch (e) {}
    var list = (data && data.IMEI_CHECK_LIST) || [];
    if (!list.length) throw new Error('IMEI မတွေ့ (empty list)');
    console.log('[CEIR] stage: verify-ok idx=' + idx + ' paymentState=' + ((list[0] && list[0].paymentState) || '?'));
    return list[0];
  }).catch(function (e) {
    // Extension-port: token timeout/empty/widget errors are retried up to
    // 3 attempts total — previously ONE timeout killed the whole check
    // (field error 2026-11-21: token timeout (verify-imei#0)).
    // Non-token errors (API !ok, empty list) are NOT retried here.
    var msg = (e && e.message) || '';
    var isTokenErr = /token timeout|token empty|widget|turnstile error|no widget|token fail/.test(msg);
    // _tokenExhausted: an inner verifyOne already used up its 3 attempts —
    // do NOT let an outer (captcha-retry) catch restart the count.
    if (isTokenErr && attemptNo < 3 && !e._tokenExhausted) {
      console.log('[CEIR] stage: verify-token-retry idx=' + idx + ' n=' + attemptNo + ' err=' + msg);
      if (attemptNo === 2) { try { healWidgetSlot('verify-device', idx); } catch (err) {} }
      return sleep(backoffMs(attemptNo)).then(function () { return verifyOne(imei, idx, attemptNo + 1); });
    }
    if (isTokenErr) { try { e._tokenExhausted = true; } catch (err) {} }
    throw e;
  });
}
function verifyEachSingle(imeis) {
  progress('Verifying ' + imeis.length + ' IMEI(s)...');
  setLoadMsg('Verifying IMEI(s)...');
  console.log('[CEIR] stage: verify-start n=' + imeis.length);
  // PANEL: sequential tokens — one visible widget, one IMEI at a time.
  var jobs = [];
  var chain = Promise.resolve();
  imeis.forEach(function (imei, idx) {
    chain = chain.then(function () {
      return verifyOne(imei, 0, 1).then(function (one) {
        jobs.push({ idx: idx, one: one });
      }, function (e) {
        var ne = new Error('IMEI ' + (idx + 1) + ': ' + ((e && e.message) || e));
        try { if (e && e.diagText) ne.diagText = e.diagText; } catch (x) {}
        throw ne;
      });
    });
  });
  return chain.then(function () { var pairs = jobs;
    pairs.sort(function (a, b) { return a.idx - b.idx; });
    console.log('[CEIR] stage: verify-done');
    return pairs.map(function (p) { return p.one; });
  });
}
function progress(m) { try { Android.onProgress(m); } catch (e) {} }
function shortImei(im) {
  return im && im.length >= 15 ? im.slice(0, 8) + ' ' + im.slice(8) : (im || '');
}

// ---------------- overlay UI ----------------
var CSS = ''
+ '.cxr{position:fixed;inset:0;z-index:2147483647;background:linear-gradient(180deg,#F4F7FD,#E8EEF9);overflow-y:auto;font-family:-apple-system,"Segoe UI",sans-serif;color:#111827;}'
+ '.cxr-in{max-width:480px;margin:0 auto;padding:18px 14px 26px;}'
+ '.cxr-h{text-align:center;margin-bottom:14px;}'
+ '.cxr-h h1{font-size:20px;font-weight:800;margin:0;color:#111827;}'
+ '.cxr-h h1 span{color:#2456D6;}'
+ '.cxr-h p{font-size:11px;color:#64748B;margin:2px 0 0;}'
+ '.cxr-card{background:#FFFFFF;border:1px solid #E2E8F0;box-shadow:0 8px 28px rgba(15,40,90,.10);border-radius:20px;padding:18px;margin-bottom:12px;}'
+ '.cxr-card h3{font-size:14px;font-weight:700;margin:0 0 10px;color:#111827;}'
+ '.cxr-chead{display:flex;justify-content:space-between;align-items:center;margin:0 0 10px;}'
+ '.cxr-chead h3{margin:0;}'
+ '.cxr-kv{display:flex;justify-content:space-between;align-items:center;padding:7px 0;border-bottom:1px solid #E2E8F0;font-size:13px;}'
+ '.cxr-kv:last-child{border-bottom:none;}'
+ '.cxr-kv .k{color:#64748B;font-weight:600;white-space:nowrap;}'
+ '.cxr-kv .v{font-weight:700;text-align:right;color:#111827;}'
+ '.cbadge{font-size:11px;padding:3px 10px;border-radius:999px;font-weight:700;white-space:nowrap;}'
+ '.cb-green{background:#E7F6EC;color:#137333;}'
+ '.cb-red{background:#FDECEC;color:#B3261E;}'
+ '.cxr-grid2{display:grid;grid-template-columns:1fr 1fr;}'
+ '.cxr-grid2>div{padding:0 8px;min-width:0;}'
+ '.cxr-grid2>div:first-child{border-right:1px dashed #E2E8F0;}'
+ '.cxr-srow{padding:7px 2px;border-bottom:1px solid #E2E8F0;}'
+ '.cxr-srow:last-child{border-bottom:none;}'
+ '.cxr-srow .sk{color:#64748B;font-weight:600;font-size:12px;margin-bottom:5px;white-space:nowrap;}'
+ '.cxr-imei{font-size:13px;margin-bottom:6px;font-weight:700;color:#111827;white-space:nowrap;}'
+ '.cxr-imei code{font-size:12px;color:#111827;font-weight:400;white-space:nowrap;}'
+ '.cxr-paid{background:#E7F6EC;border:2px solid #16A34A;text-align:center;}'
+ '.cxr-paid .t{font-size:18px;font-weight:800;color:#137333;margin-bottom:8px;}'
+ '.cxr-btn{width:100%;padding:16px;font-size:16px;font-weight:800;border:none;border-radius:16px;cursor:pointer;margin-top:8px;}'
+ '.cxr-bp{background:linear-gradient(135deg,#2456D6,#1E40AF);color:#FFFFFF;box-shadow:0 8px 20px rgba(36,86,214,.35);}'
+ '.cxr-bd{background:#E2E8F0;color:#111827;}'
+ '.cxr-row2{display:flex;gap:8px;}'
+ '.cxr-row2 .cxr-btn{margin-top:8px;}'
+ '.cxr-copy{font-size:12px;padding:6px 12px;border-radius:8px;border:1px solid #CBD5E1;background:#FFFFFF;cursor:pointer;font-weight:700;color:#64748B;}'
+ '.cxr-imeirow{display:flex;align-items:center;justify-content:space-between;gap:8px;}'
+ '.cxr-load{text-align:center;padding:60px 20px;color:#64748B;font-size:14px;}'
+ '.cxr-spin{width:36px;height:36px;border:4px solid #E2E8F0;border-top-color:#2456D6;border-radius:50%;margin:0 auto 16px;animation:cxrspin 1s linear infinite;}'
+ '@keyframes cxrspin{to{transform:rotate(360deg);}}'
+ '.cxr-err{background:#FDECEC;border:1px solid #F3B8B3;color:#B3261E;border-radius:12px;padding:14px;font-size:14px;}'
+ '.cxr-diag{background:#0A0A0B;color:#CBD5E1;border:1px solid #26262B;font-family:monospace;font-size:11px;line-height:1.5;border-radius:8px;padding:10px;white-space:pre-wrap;word-break:break-word;max-height:320px;overflow:auto;margin:10px 0;}';

function ensureOverlay() {
  var root = document.getElementById('cxr-root');
  if (root) return root;
  var st = document.createElement('style');
  st.textContent = CSS;
  document.head.appendChild(st);
  root = document.createElement('div');
  root.id = 'cxr-root';
  root.className = 'cxr';
  root.innerHTML = '<div class="cxr-in" id="cxr-in"></div>';
  document.body.appendChild(root);
  try {
    new MutationObserver(function () {
      if (!document.getElementById('cxr-root')) document.body.appendChild(root);
    }).observe(document.body, { childList: true });
  } catch (e) {}
  return root;
}
function setHtml(html) {
  ensureOverlay();
  document.getElementById('cxr-in').innerHTML = html;
}
function headerHtml(sub) { return ''; }
function showLoading(msg) {
  setHtml(headerHtml('secure check')
    + '<div class="cxr-card">'
    + '<div style="display:flex;gap:10px">'
    + '<div id="cxr-chip-clear" style="flex:1;background:#FFFBEB;border:1px solid #FDE68A;border-radius:14px;padding:11px;text-align:center;font-size:13px;font-weight:800;color:#92400E">Clearance \u1005\u1010\u1004\u103a\u1014\u1031</div>'
    + '<div id="cxr-chip-ts" style="flex:1;background:#FFFBEB;border:1px solid #FDE68A;border-radius:14px;padding:11px;text-align:center;font-size:13px;font-weight:800;color:#92400E">Turnstile \u1005\u1010\u1004\u103a\u1014\u1031</div></div>'
    + '<div style="margin-top:14px;border:1.5px dashed #F59E0B;background:#FFFBEB;border-radius:16px;padding:18px;text-align:center">'
    + '<div style="font-weight:700;font-size:15px;color:#0B1220">Verify you are human</div>'
    + '<div style="font-size:11px;color:#94A3B8;margin:3px 0 10px">Cloudflare Turnstile \u2014 manual \u101c\u102d\u102f\u101b\u1004\u103a \u1012\u102e\u1019\u103e\u102c\u1015\u1032 \u1014\u103e\u102d\u1015\u103a</div>'
    + '<div id="cxr-ts-slot"></div></div>'
    + '<div class="cxr-load" style="padding:18px"><div class="cxr-spin"></div><div id="cxr-loadmsg">' + esc(msg || 'Checking...') + '</div></div>'
    + '</div>');
}
function setLoadMsg(m) {
  var el = document.getElementById('cxr-loadmsg');
  if (el) el.textContent = m;
}
window.__cxr_setLoadMsg = setLoadMsg;

function copyBtnHtml(imei) {
  return '<button class="cxr-copy" data-imei="' + esc(imei) + '" onclick="__cxr_copy(this)">📋 Copy</button>';
}
window.__cxr_copy = function (btn) {
  var imei = btn.getAttribute('data-imei') || '';
  try { Android.copyText(imei); } catch (e) {}
  btn.textContent = '✓ Copied';
  setTimeout(function () { btn.textContent = '📋 Copy'; }, 1500);
};
window.__cxr_copyBoth = function (btn, a, b) {
  try { Android.copyText(a + '\n' + b); } catch (e) {}
  btn.textContent = '✓ Copied';
  setTimeout(function () { btn.textContent = '📋 Copy both'; }, 1500);
};
var __cxr_lastDiag = '';
window.__cxr_copyDiag = function (btn) {
  var t = __cxr_lastDiag || '';
  var done = function () { btn.textContent = '✓ Copied'; setTimeout(function () { btn.textContent = '📋 Copy diagnostics'; }, 1500); };
  try { Android.copyText(t); done(); return; } catch (e) {}
  try {
    if (navigator.clipboard && navigator.clipboard.writeText) { navigator.clipboard.writeText(t).then(done, function () {}); }
  } catch (e) {}
};
window.__cxr_back = function () { try { Android.goBack(); } catch (e) {} };
window.__cxr_retry = function () { try { Android.retryCheck(); } catch (e) {} };
function buttonsHtml() {
  return '<div class="cxr-row2">'
    + '<button class="cxr-btn cxr-bd" onclick="__cxr_back()">← Back</button>'
    + '</div>';
}

function creditHtml() { return ''; } // footer credit removed (phone 2026-12-22); header gold kept

function deviceCardHtml(info, brand, model) {
  function row(k, v) {
    return '<div class="cxr-kv"><span class="k">' + esc(k) + '</span><span class="v">' + esc(v || '—') + '</span></div>';
  }
  return '<div class="cxr-card"><h3>📱 Device</h3>'
    + row('Manufacturer', info.gsmaManufacturer)
    + row('Brand', brand)
    + '<div class="cxr-kv"><span class="k">Model</span><span class="v" style="color:#B8860B;font-weight:800">' + esc(model || '—') + '</span></div>'
    + row('Allocation date', info.gsmaAllocationDate)
    + row('Operating system', info.gsmaOperatingSystem)
    + row('Device type', info.gsmaDeviceType)
    + '</div>';
}

function statusColHtml(r, idx, showTax) {
  var im = r.IMEI || '';
  var h = '<div><div class="cxr-imei">IMEI ' + (idx + 1) + '<br><code>' + esc(shortImei(im)) + '</code></div>'
    + '<div class="cxr-srow"><div class="sk">IMEI Status</div><div>' + badge('✓ Correct', 'green') + '</div></div>';
  if (showTax) h += '<div class="cxr-srow"><div class="sk">Tax Payment</div><div>' + payBadge(r.paymentState) + '</div></div>';
  h += '<div class="cxr-srow"><div class="sk">Blocking</div><div>' + blockBadge(r.blockState) + '</div></div></div>';
  return h;
}

function statusHeadHtml(list) {
  var a = ((list[0] || {}).IMEI) || '';
  var b = ((list[1] || {}).IMEI) || '';
  return '<div class="cxr-chead"><h3>📊 Status</h3>'
    + '<button class="cxr-copy" onclick="__cxr_copyBoth(this,\'' + esc(a) + '\',\'' + esc(b) + '\')">📋 Copy both</button></div>';
}

function renderPaid(list) {
  var first = list[0] || {};
  var t = tacLookup(first.IMEI || '');
  var b = (t && t.brand) || '—';
  var m = (t && t.model) || '—';
  var cols = list.map(function (r, i) { return statusColHtml(r, i, true); }).join('');
  setHtml(headerHtml('check result')
    + '<div class="cxr-card cxr-paid"><div class="t">✅ Paid — Done</div>'
    + '<div style="font-size:15px"><span style="color:#64748B;font-size:13px;font-weight:600">Brand</span> '
    + '<span style="color:#2456D6;font-weight:800">' + esc(b) + '</span>'
    + '&nbsp;&nbsp;<span style="color:#64748B;font-size:13px;font-weight:600">Model</span> '
    + '<span style="color:#2456D6;font-weight:800">' + esc(m) + '</span></div></div>'
    + '<div class="cxr-card">' + statusHeadHtml(list) + '<div class="cxr-grid2">' + cols + '</div></div>'
    + buttonsHtml() + creditHtml());
}

function renderUnpaid(list, info, brand, model) {
  __cxr_state = { list: list, info: info, brand: brand, model: model, imeis: list.map(function (r) { return r.IMEI || ''; }).filter(Boolean) };
  var cols = list.map(function (r, i) { return statusColHtml(r, i, true); }).join('');
  setHtml(headerHtml('check result')
    + deviceCardHtml(info, brand, model)
    + '<div class="cxr-card">' + statusHeadHtml(list) + '<div class="cxr-grid2">' + cols + '</div>'
    + '<button class="cxr-btn cxr-bp" onclick="__cxr_register()">📝 Register ဆက်လုပ်မယ်</button></div>'
    + buttonsHtml() + creditHtml());
}

function renderError(msg, diagText) {
  __cxr_lastDiag = diagText || '';
  var d = ''; // diagnostics stay in Log bar only, never on panel
  setHtml(headerHtml('error')
    + '<div class="cxr-err">⚠️ ' + esc(msg) + '<div style="margin-top:8px;font-size:13px">WiFi/data စစ်ပါ။ မရရင် VPN ဖွင့်ပြီး ပြန်စမ်းပါ။</div></div>'
    + '<button class="cxr-btn cxr-bp" onclick="__cxr_retry()">↻ ပြန်စမ်း (Retry)</button>'
    + d
    + buttonsHtml());
}

// ---------------- main check flow ----------------
var checkRunning = false;
window.receiveImeis = function (imei1, imei2) {
  if (checkRunning) return;
  checkRunning = true;
  doCheck(imei1, imei2).catch(function (e) {
    var msg = (e && e.message) || String(e);
    progress('Error: ' + msg);
    renderError(msg, e && e.diagText);
    try { Android.onError(msg); } catch (err) {}
    checkRunning = false;
  });
};

function doCheck(imei1, imei2) {
  var imeis = [];
  if (imei1) imeis.push(String(imei1));
  if (imei2) imeis.push(String(imei2));
  if (!imeis.length) return Promise.reject(new Error('IMEI မရှိ'));

  window.__cxr_imei_mask = imeis.map(function (x) { return x.slice(0, 2) + '••••••••••' + x.slice(-3); }).join('  ');
  showLoading('Checking IMEI...');
  setChip('cxr-chip-clear', '✓ Clearance', true);
  progress('Checking IMEI...');
  console.log('[CEIR] stage: check-start');

  return ensureTurnstile().then(function (okTs) {
    if (!okTs) throw new Error('Turnstile မပွင့် (network စစ်ပါ)');
    hookTurnstile();
    // Fix D: pre-mint the device-data token NOW, in parallel with the Verifies,
    // so the unpaid path doesn't pay another full token round-trip afterwards.
    // If the pre-mint fails, finishUnpaid falls back to a queued mint.
    var deviceTokenP = null; // sequential: device-data token minted after verifies
    // Paid-status ground truth: single IMEI/Verify per IMEI (VNI paymentState is unreliable).
    return verifyEachSingle(imeis).then(function (resolved) {
      return { resolved: resolved, deviceTokenP: deviceTokenP };
    });
  }).then(function (out) {
    var allPaid = out.resolved.every(isPaidResult);
    if (allPaid) {
      return finishPaid(out.resolved);
    }
    return finishUnpaid(out.resolved, imeis, out.deviceTokenP);
  });
}

function finishPaid(list) {
  progress('Paid ✓');
  // TAC brand/model must be saved too, otherwise History shows "Unknown Device"
  // (renderPaid does its own tacLookup for display only).
  var first = (list && list[0]) || {};
  var t = tacLookup(first.IMEI || '');
  var brand = (t && t.brand) ? t.brand : '';
  var model = (t && t.model) ? t.model : '';
  var out = buildResultJson(list, {}, brand, model);
  try { Android.onResult(JSON.stringify(out)); } catch (e) {}
  renderPaid(list);
  checkRunning = false;
}

function finishUnpaid(list, imeis, deviceTokenP) {
  progress('Loading device info...');
  setLoadMsg('Loading device info...');
  console.log('[CEIR] stage: device-info-start');
  return apiJSON('GET', '/openapi/API/Device/personal-device-info?imei=' + encodeURIComponent(imeis[0]), null, deviceTokenP)
    .then(function (r) {
      console.log('[CEIR] stage: device-info-done ok=' + r.ok);
      var info = r.json || {};
      var t = tacLookup(imeis[0]);
      var brand = (t && t.brand) ? t.brand : (info.gsmaBrandName || '');
      var model = (t && t.model) ? t.model : (info.gsmaModelName || '');
      progress('Done ✓');
      var out = buildResultJson(list, info, brand, model);
      try { Android.onResult(JSON.stringify(out)); } catch (e) {}
      renderUnpaid(list, info, brand, model);
      checkRunning = false;
    }, function (e) {
      // device-info fail → status only
      progress('Done ✓');
      var out = buildResultJson(list, {}, '', '');
      try { Android.onResult(JSON.stringify(out)); } catch (e2) {}
      renderUnpaid(list, {}, '', '');
      checkRunning = false;
    });
}

function buildResultJson(list, info, brand, model) {
  return {
    deviceInfo: {
      manufacturer: info.gsmaManufacturer || '',
      brand: brand || info.gsmaBrandName || '',
      model: model || info.gsmaModelName || '',
      allocationDate: info.gsmaAllocationDate || '',
      operatingSystem: info.gsmaOperatingSystem || '',
      deviceType: info.gsmaDeviceType || ''
    },
    imeiResults: list.map(function (r) {
      var bs = String(r.blockState || '').toLowerCase();
      var st = paidStateOf(r.paymentState);
      var tax = st === 'paid' ? 'Paid' : (st === 'unpaid' ? 'Unpaid' : String(r.paymentState || 'Unknown'));
      var blk = (bs.indexOf('unblock') !== -1 || bs.indexOf('allow') !== -1) ? 'Allowed' : 'Blocked';
      return {
        imei: r.IMEI || '',
        // Item 7: CEIR flags bad IMEIs — surface it instead of hardcoding 'Correct'
        imeiStatus: r.Incorrect === true ? 'IMEI မမှန်ဘူး' : 'Correct',
        taxPayment: tax,
        blockingStatus: blk
      };
    })
  };
}

// ---------------- Register + Pay (Turnstile method, smali evidence 2026-12-22) ----------------
// Pipeline exact from CeirApi smali/dex:
//  registerImeis: POST /openapi/API/IMEI/RegistrationRequest?source=&altchaData=<token action register-request>
//    body {imeisList:[{imeis:[..]}], applicant:{id,requestId,taxpayerType,isForeigner,tin,
//    fullName,nationalId,birthday,phone,email,address,taxOfficeCode,taxOfficeDivision,
//    regionCode,townshipCode,uin}} -> {HasError,ErrorMessage,Registry:{DeclarationID,DeclarationHash,basePriceSum,...}}
//  lists: GET /backoffice/tax-region (action tax-office-state-list), /backoffice/tax-office?regionCode=
//    (tax-office-list), /Filters/document-type (document-type-list); township static ext list, no API
//  submitPayment/submitToPhub: POST /openapi/API/phub/payment?declarationHash=&altchaData=<payment-hub>
//    body applicant object -> HTML with hidden EncryptedPayload (or already PAID)
//  submitToIrd: POST form EncryptedPayload -> onlinepayment.ird.gov.mm/transaction/ird/v2.0/request
//    -> HTML processId/irdReferenceId/amount/type/tin_number (native bridge Android.nativeIrd)
//  checkPaymentResult: GET /openapi/API/phub/payment-check-result?declarationHash=&altchaData=<payment-result>
// UNKNOWN: sitekeys for new actions (fallback hooked/default), taxOfficeDivision value,
//  applicant id/requestId source, IRD final user payment page step.
var __cxr_state = null;
function fieldHtml(id, label, type, val) {
  return '<div style="margin-bottom:10px"><div style="font-size:12px;font-weight:700;color:#64748B;margin-bottom:4px">' + esc(label) + '</div>'
    + '<input id="' + id + '" type="' + (type || 'text') + '" value="' + esc(val || '') + '" style="width:100%;box-sizing:border-box;height:46px;padding:0 12px;border:1px solid #CBD5E1;border-radius:12px;font-size:15px"></div>';
}
function selectHtml(id, label) {
  return '<div style="margin-bottom:10px"><div style="font-size:12px;font-weight:700;color:#64748B;margin-bottom:4px">' + esc(label) + '</div>'
    + '<select id="' + id + '" style="width:100%;box-sizing:border-box;padding:12px;border:1px solid #CBD5E1;border-radius:12px;font-size:15px;background:#fff"><option value="">Loading...</option></select></div>';
}
function fillSelect(id, items, valKey, labelKeys) {
  var el = document.getElementById(id); if (!el) return;
  el.innerHTML = '<option value="">— ရွေးပါ —</option>' + items.map(function (it) {
    var lab = labelKeys.map(function (k) { return it[k]; }).filter(Boolean)[0] || ''; // display name only, codes hidden
    // ext v115: tax office option value=officeCode, dataset.division=officeMainCode
    var div = it.officeMainCode != null ? ' data-division="' + esc(it.officeMainCode) + '"' : '';
    return '<option value="' + esc(it[valKey] != null ? it[valKey] : '') + '"' + div + '>' + esc(lab || it[valKey] || '') + '</option>';
  }).join('');
}
function listOf(j) {
  if (Array.isArray(j)) return j;
  if (j && Array.isArray(j.data)) return j.data;
  if (j && Array.isArray(j.result)) return j.result;
  return [];
}

// ---- National ID static data (ext v115 exact: state ၁-၁၄, township per state, citizenship) ----
var NID_STATES = ['၁','၂','၃','၄','၅','၆','၇','၈','၉','၁၀','၁၁','၁၂','၁၃','၁၄'];
var NID_TOWNSHIPS = {"၁": ["ဗမန", "ဒဖယ", "ဟပန", "ကမန", "ကမတ", "ကပတ", "ခဘဒ", "ခလဖ", "ခဖန", "လဂန", "မကန", "မကတ", "မခဘ", "မလန", "မမန", "မညန", "မစန", "နမန", "ပနဒ", "ပတအ", "ပဝန", "ဖကန", "ဆဘန", "ဆဒန", "ဆလန", "ဆပဘ", "တနန", "ဝမန", "ရဗယ", "ရကန", "အဂယ", "ဆဘတ"], "၂": ["ဘလခ", "ဒမဆ", "လကန", "မစန", "ဖဆန", "ဖရဆ", "ရတန", "ရသန"], "၃": ["ဘအန", "ဘဂလ", "ဘကလ", "ဘသဆ", "ကဒန", "ကကရ", "ကမမ", "ကဆက", "လဘန", "လသန", "မဝတ", "ပကန", "ဖအန", "ဖပန", "စကလ", "သတက", "သတန", "ဝလမ", "ရရသ"], "၄": ["ဟခန", "ထတလ", "ကခန", "ကပလ", "မတန", "မတပ", "ပလဝ", "ဖလန", "ဆမန", "တတန", "တဇန", "ရခဒ", "ရဇန"], "၅": ["အတန", "အရတ", "ဗမန", "ဘတလ", "ဒဟန", "ဒပယ", "ဟမလ", "ဆမရ", "ထခန", "ထပခ", "ကဘလ", "ကလထ", "ကလန", "ကလတ", "ကလဝ", "ကမန", "ကနန", "ကသန", "ခဥန", "ခဥတ", "ခပန", "ခတန", "လဟန", "လရန", "မကန", "မလန", "မမန", "မမတ", "မပလ", "မသန", "မရန", "နယန", "ငဇန", "ပလဘ", "ပလန", "ပဆန", "ဖပန", "စကန", "ဆလက", "တမန", "တဆန", "ဝလန", "ဝသန", "ရဘန", "ယမပ", "ရဥန", "ရသက"], "၆": ["ဘပန", "ထဝန", "ကလအ", "ကစန", "ကသန", "ကရရ", "ခမက", "လလန", "မအန", "မအရ", "မမန", "မတန", "ငရက", "ပကမ", "ပလန", "ပလတ", "တနသ", "တသရ", "သရခ", "ရဖန"], "၇": ["အဖန", "အတန", "ဒဥန", "ထတပ", "ကကန", "ကပက", "ကတခ", "ကတတ", "ကဝန", "လပတ", "မဒန", "မလန", "မညန", "နတလ", "ညလပ", "ပခန", "ပခတ", "ပမန", "ပနက", "ပတလ", "ပတန", "ပတဆ", "ပတတ", "ဖမန", "တငန", "သကန", "သနပ", "သဆန", "သဝတ", "ဝမန", "ရကန", "ရတန", "ရတရ", "ဇကန"], "၈": ["အလန", "ဂဂန", "ထလန", "ကထန", "ကမန", "ခမန", "မဘန", "မထန", "မကန", "မလန", "မမန", "မတန", "မသန", "နမန", "ငဖန", "ပခက", "ပမန", "ပဖန", "စကန", "စလန", "ဆမန", "ဆပဝ", "ဆဖန", "စတရ", "တတက", "သရန", "ရမန", "ရနခ", "ရစက"], "၉": ["အမရ", "အမဇ", "ဥတသ", "ဒခသ", "ကမန", "ကပတ", "ကဆန", "ခအဇ", "ခမစ", "လဝန", "မဟမ", "မထလ", "မကန", "မခန", "မလန", "မမန", "မနမ", "မနတ", "မတရ", "မသန", "မရမ", "မရတ", "နထက", "ငသရ", "ငဇန", "ညဥန", "ပဘန", "ပဗသ", "ပကခ", "ပမန", "ပဥလ", "ပသက", "စကန", "စကတ", "တကန", "တကတ", "တတဥ", "တသန", "သပက", "သစန", "ဝတန", "ရကန", "ရမသ", "ဇဗသ", "ဇယသ"], "၁၀": ["ဘလန", "ကထန", "ကခမ", "ကမရ", "ခဆန", "ခဇန", "လမန", "မဒန", "မလမ", "ပမန", "သထန", "သဖရ", "ရမန"], "၁၁": ["အမန", "ဘသတ", "ဂမန", "ကဖန", "ကတလ", "ကတန", "မအန", "မအတ", "မဥန", "မပန", "မပတ", "ပတန", "ပဏတ", "ပနတ", "စတန", "တကန", "တပဝ", "သတန", "ရဗန", "ရသတ", "မတန", "ပဏက"], "၁၂": ["အလန", "အစန", "ဗဟန", "ဗတထ", "ဒဂမ", "ဒဂန", "ဒဂဆ", "ဒဂတ", "ဒဂရ", "ဒလန", "ဒပန", "ထတပ", "ကကက", "ကခက", "ကမန", "ကမတ", "ကမရ", "ကတန", "ကတတ", "ခရန", "လကန", "လမန", "လမတ", "လသန", "လသယ", "မဘန", "မဂဒ", "မဂတ", "မရက", "ဥကမ", "ဥကတ", "ပဘတ", "ပဇတ", "ဆကခ", "ဆကန", "စခန", "တကန", "တမန", "တတထ", "တတန", "သဃက", "သကတ", "သခန", "သလန", "ရကန", "ရပသ", "လယရ", "လယန"], "၁၃": ["အပန", "အတန", "အသယ", "ဟဟန", "ဟမန", "ဟပန", "ဟပတ", "ကဟန", "ကကန", "ကခန", "ကလဒ", "ကလထ", "ကလန", "ကလတ", "ကမန", "ကတလ", "ကတန", "ကတတ", "ကသန", "ခလန", "ခရဟ", "လကန", "လခန", "လခတ", "လလန", "လရန", "မဘန", "မဟရ", "မထန", "မထတ", "မကန", "မကတ", "မခန", "မခတ", "မလန", "မလတ", "မမထ", "မမန", "မမတ", "မနန", "မငန", "မပန", "မပတ", "မဖန", "မဖတ", "မယတ", "မဆန", "မစတ", "မဆတ", "မတန", "မတတ", "မယထ", "မယန", "မရန", "မရတ", "နဆန", "နခန", "နခတ", "နမတ", "နဖန", "နစန", "နတရ", "ညရန", "ပလန", "ပလတ", "ပပက", "ပဆန", "ပဆတ", "ပတယ", "ပဝန", "ဖခန", "ဆဆန", "တကန", "တခလ", "တလန", "တမည", "တတန", "တယန", "သနန", "သပန", "ရငန", "ရညန", "ရစန", "ပယန"], "၁၄": ["အဂပ", "အမန", "အမတ", "ဘကလ", "ဒဒရ", "ဓနဖ", "ဟကက", "ဟသတ", "ကကထ", "ကကန", "ကခန", "ကလန", "ကပန", "လမန", "လပတ", "မအန", "မအပ", "မမက", "မမန", "ငပတ", "ငဆန", "ငသခ", "ငရက", "ညတန", "ပစလ", "ပတန", "ပသအ", "ပသန", "ပသရ", "ဖပန", "သပန", "ဝခမ", "ရကန", "ရသယ", "ဇလန"]};
var NID_CITIZENSHIP = [{display:'နိုင်',code:'N'},{display:'ဧည့်',code:'AC'},{display:'ပြု',code:'NC'},{display:'စ',code:'V'}];
function nidSelectHtml(id, label) {
  return '<div><div style="font-size:11px;font-weight:700;color:#64748B;margin-bottom:4px;white-space:nowrap;text-align:center">' + esc(label) + '</div>'
    + '<select id="' + id + '" style="width:100%;height:46px;box-sizing:border-box;padding:0 2px;border:1px solid #CBD5E1;border-radius:12px;font-size:15px;background:#fff;text-align:center;text-align-last:center"></select></div>';
}
function fillNidTownships(state, restore) {
  var el = document.getElementById('f-nidTownship'); if (!el) return;
  var list = NID_TOWNSHIPS[state] || [];
  el.innerHTML = list.map(function (t) { return '<option value="' + esc(t) + '">' + esc(t) + '</option>'; }).join('');
  if (restore) el.value = restore;
}
function initNidSelects(saved) {
  var st = document.getElementById('f-nidState');
  if (st) {
    st.innerHTML = NID_STATES.map(function (v) { return '<option value="' + v + '">' + v + '</option>'; }).join('');
    if (saved.nidState) st.value = saved.nidState;
    fillNidTownships(st.value, saved.nidTownship);
    st.onchange = function () { fillNidTownships(st.value, ''); persistProfile(); };
  }
  var ct = document.getElementById('f-nidCitizenship');
  if (ct) {
    ct.innerHTML = NID_CITIZENSHIP.map(function (c) { return '<option value="' + esc(c.display) + '" data-code="' + c.code + '">' + esc(c.display) + '</option>'; }).join('');
    if (saved.nidCitizenship) ct.value = saved.nidCitizenship;
  }
  var day = document.getElementById('f-birthDay');
  if (day) { day.innerHTML = Array.from({length:31},function(_,i){return '<option value="'+(i+1)+'">'+(i+1)+'</option>';}).join(''); if (saved.birthDay) day.value = saved.birthDay; }
  var mon = document.getElementById('f-birthMonth');
  if (mon) { var names=['January','February','March','April','May','June','July','August','September','October','November','December'];
    mon.innerHTML = names.map(function(n,i){return '<option value="'+(i+1)+'">'+n+'</option>';}).join(''); if (saved.birthMonth) mon.value = saved.birthMonth; }
}

// ---- Profile store (localStorage, multiple profiles; values never logged) ----
var PROFILE_KEY = 'cxr_profiles_v1';
function loadProfiles() {
  try { var j = JSON.parse(localStorage.getItem(PROFILE_KEY) || '{}'); if (j && j.list) return j; } catch (e) {}
  return { list: [{ name: 'Phone', data: {} }], active: 0 };
}
function saveProfiles(p) { try { localStorage.setItem(PROFILE_KEY, JSON.stringify(p)); } catch (e) {} }
var __profiles = loadProfiles();
function activeProfile() { return __profiles.list[__profiles.active] || __profiles.list[0]; }
function profileRowHtml() {
  var opts = __profiles.list.map(function (pr, i) {
    return '<option value="' + i + '"' + (i === __profiles.active ? ' selected' : '') + '>' + esc(pr.name) + '</option>';
  }).join('');
  function btn(label, fn) { return '<button class="cxr-copy" style="flex:0 0 44px;height:44px;padding:0;text-align:center" onclick="' + fn + '">' + label + '</button>'; }
  return '<div class="cxr-card" style="display:flex;gap:6px;align-items:center;padding:12px">'
    + '<select id="cxr-profile-sel" onchange="__cxr_profileSelect(this.value)" style="flex:1;min-width:0;height:44px;padding:0 10px;border:1px solid #CBD5E1;border-radius:12px;font-size:15px;background:#fff">' + opts + '</select>'
    + btn('+', '__cxr_profileAdd()') + btn('✎', '__cxr_profileRename()') + btn('🗑', '__cxr_profileDel()')
    + btn('📤', '__cxr_profileExport()') + btn('📥', '__cxr_profileImport()')
    + '<input id="cxr-profile-file" type="file" accept="application/json,.json" style="display:none" onchange="__cxr_profileImportFile(this)">'
    + '</div>';
}
window.__cxr_profileSelect = function (v) { __profiles.active = parseInt(v, 10) || 0; saveProfiles(__profiles); mark('t_profile_select', {}); window.__cxr_register(); };
window.__cxr_profileAdd = function () { var n = prompt('Profile name'); if (!n) return; __profiles.list.push({ name: n, data: {} }); __profiles.active = __profiles.list.length - 1; saveProfiles(__profiles); window.__cxr_register(); };
window.__cxr_profileRename = function () { var pr = activeProfile(); var n = prompt('Rename profile', pr.name); if (!n) return; pr.name = n; saveProfiles(__profiles); window.__cxr_register(); };
window.__cxr_profileDel = function () { if (__profiles.list.length <= 1) return; if (!confirm('Delete profile "' + activeProfile().name + '"?')) return; __profiles.list.splice(__profiles.active, 1); __profiles.active = 0; saveProfiles(__profiles); window.__cxr_register(); };
window.__cxr_profileExport = function () {
  var text = JSON.stringify(__profiles, null, 2);
  try { Android.saveTextFile('ceir-profiles.json', text); } catch (e) {
    var blob = new Blob([text], { type: 'application/json' });
    var a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = 'ceir-profiles.json'; a.click();
  }
  mark('t_profile_export', {});
};
window.__cxr_profileImport = function () { var f = document.getElementById('cxr-profile-file'); if (f) f.click(); };
window.__cxr_profileImportFile = function (input) {
  var file = input.files && input.files[0]; if (!file) return;
  file.text().then(function (t) {
    var j = JSON.parse(t);
    if (j && Array.isArray(j.list) && j.list.length) { __profiles = j; __profiles.active = 0; saveProfiles(__profiles); mark('t_profile_import', {}); window.__cxr_register(); }
  }).catch(function () {});
};
var PROFILE_FIELDS = ['fullName','nationalId','nidState','nidTownship','nidCitizenship','nidRegNo','birthDay','birthMonth','birthYear','birthday','phone','email','address','taxpayerType','region','taxOffice','taxOfficeDivision','township','docType'];
function collectProfile() {
  var d = {};
  PROFILE_FIELDS.forEach(function (k) { d[k] = formVal('f-' + k); });
  var off = document.getElementById('f-taxOffice');
  if (off && off.selectedIndex >= 0 && off.options[off.selectedIndex]) d.taxOfficeDivision = off.options[off.selectedIndex].dataset.division || d.taxOfficeDivision || '';
  return d;
}
function persistProfile() { var pr = activeProfile(); pr.data = collectProfile(); saveProfiles(__profiles); }
function applyProfile() {
  var d = (activeProfile() || {}).data || {};
  PROFILE_FIELDS.forEach(function (k) { var el = document.getElementById('f-' + k); if (el && d[k]) el.value = d[k]; });
  // parse saved nationalId / birthday into split fields if needed
  if (d.nationalId && !d.nidState) {
    var m = String(d.nationalId).match(/^(\d+)\/([^(]+)\(([^)]*)\)(.+)$/);
    if (m) { setVal('f-nidState', m[1]); setVal('f-nidTownship', m[2]); setVal('f-nidCitizenship', m[3]); setVal('f-nidRegNo', m[4]); }
  }
  if (d.birthday && !d.birthYear) {
    var b = String(d.birthday).split('-');
    if (b.length === 3) { setVal('f-birthYear', b[0]); setVal('f-birthMonth', b[1]); setVal('f-birthDay', b[2]); }
  }
}
function setVal(id, v) { var el = document.getElementById(id); if (el) el.value = v; }

// ---- Evidence image auto compress (ext-style: canvas resize + JPEG, quality kept) ----
var __evidence = {}; // key -> {blob, name}
function compressImage(file, onProgress) {
  // Ext exact algorithm: only compress if >500KB (targetKB=500, minKB=400).
  // Canvas JPEG quality start 0.92; scale sqrt(450KB/size) clamp 0.5..0.95,
  // width min 400 / height min 300, retry max 8, keep best <=500KB, stop >=400KB.
  // Under 400KB: scale up sqrt(450KB/size) clamp max 1.3, max 4, never exceed original.
  // Still >500KB: quality -=0.05 down to 0.3 floor. (Ext worker 25s timeout -> main thread fallback; app main thread, same numbers.)
  var targetKB = 500, minKB = 400;
  if (file.size <= targetKB * 1024) return Promise.resolve({ blob: file, name: file.name, compressed: false });
  return createImageBitmap(file).then(function (bmp) {
    var origW = bmp.width, origH = bmp.height;
    function render(w, h, quality) {
      var canvas = document.createElement('canvas');
      canvas.width = Math.max(400, Math.round(w)); canvas.height = Math.max(300, Math.round(h));
      canvas.getContext('2d').drawImage(bmp, 0, 0, canvas.width, canvas.height);
      return new Promise(function (resolve, reject) {
        canvas.toBlob(function (blob) {
          if (!blob) { reject(new Error('canvas.toBlob returned null')); return; }
          resolve(blob);
        }, 'image/jpeg', quality);
      });
    }
    var quality = 0.92, best = null, w = origW, h = origH, attempt = 0;
    function step() {
      attempt++;
      if (onProgress) onProgress(Math.min(95, attempt * 10));
      return render(w, h, quality).then(function (blob) {
        var kb = blob.size / 1024;
        if (kb <= targetKB && (!best || blob.size > best.size)) best = blob;
        if (kb <= targetKB && kb >= minKB) return blob;
        if (kb > targetKB && attempt < 8) {
          var scale = Math.sqrt((450 * 1024) / blob.size);
          scale = Math.max(0.5, Math.min(0.95, scale));
          w = Math.max(400, w * scale); h = Math.max(300, h * scale);
          return step();
        }
        if (kb < minKB && attempt < 4) {
          var up = Math.min(1.3, Math.sqrt((450 * 1024) / blob.size));
          var nw = Math.min(origW, w * up), nh = Math.min(origH, h * up);
          if (nw <= w && nh <= h) return best || blob;
          w = nw; h = nh;
          return step();
        }
        if (kb > targetKB && quality > 0.3) {
          quality = Math.max(0.3, quality - 0.05);
          return render(w, h, quality).then(function (b2) {
            if (b2.size / 1024 <= targetKB) return b2;
            if (quality > 0.3) { attempt = 0; return step(); }
            return best || b2;
          });
        }
        return best || blob;
      });
    }
    return step().then(function (blob) {
      if (onProgress) onProgress(100);
      return { blob: blob, name: (file.name || 'evidence').replace(/\.[^.]+$/, '') + '.jpg', compressed: true };
    });
  });
}
window.__cxr_evidencePick = function (key, input) {
  var file = input.files && input.files[0]; if (!file) return;
  var st = document.getElementById('ev-st-' + key);
  if (st) st.textContent = '⏳ compressing ' + Math.round(file.size / 1024) + 'KB…';
  mark('t_evidence_compress_start', { key: key, kb: Math.round(file.size / 1024) });
  compressImage(file, function (pct) { if (st) st.textContent = '⏳ compressing ' + Math.round(file.size / 1024) + 'KB… ' + pct + '%'; }).then(function (out) {
    __evidence[key] = out;
    if (st) st.textContent = '✅ ' + out.name + ' (' + Math.round(out.blob.size / 1024) + 'KB' + (out.compressed ? ', compressed ' + Math.round(out.blob.size / 1024) + 'KB' : '') + ')';
    mark('t_evidence_compress_ok', { key: key, kb: Math.round(out.blob.size / 1024), compressed: !!out.compressed });
  }).catch(function (e) {
    __evidence[key] = { blob: file, name: file.name, compressed: false };
    if (st) st.textContent = '⚠️ compress မရ — original ' + Math.round(file.size / 1024) + 'KB';
    mark('t_evidence_compress_err', { key: key });
  });
};
function evidenceFieldHtml(key, label) {
  return '<div style="border:1px solid #CBD5E1;border-radius:14px;padding:12px;margin-bottom:10px;background:#F8FAFC">'
    + '<div style="font-weight:700;font-size:14px;margin-bottom:8px">' + esc(label) + '</div>'
    + '<input type="file" accept="image/*" onchange="__cxr_evidencePick(\'' + key + '\',this)" style="font-size:13px">'
    + '<div id="ev-st-' + key + '" style="font-size:12px;color:#64748B;margin-top:6px">No file chosen</div></div>';
}
function uploadEvidences(hash) {
  var keys = Object.keys(__evidence);
  if (!keys.length || !hash) return Promise.resolve({ uploaded: 0 });
  var CANDIDATES = ['files', 'file', 'evidence', 'attachments', 'upload'];
  var remembered = null;
  try { remembered = localStorage.getItem('cxr_evidence_field'); } catch (e) {}
  if (remembered && CANDIDATES.indexOf(remembered) > 0) { CANDIDATES.splice(CANDIDATES.indexOf(remembered), 1); CANDIDATES.unshift(remembered); }
  function attempt(i) {
    if (i >= CANDIDATES.length) return Promise.resolve({ uploaded: 0 });
    return freshTokenQueued('update-evidence').then(function (token) {
      var fd = new FormData();
      keys.forEach(function (k) { fd.append(CANDIDATES[i], __evidence[k].blob, __evidence[k].name); });
      mark('t_evidence_upload_start', { count: keys.length, field: CANDIDATES[i] });
      return fetch(API_BASE + '/openapi/API/declaration-file?declarationHash=' + encodeURIComponent(hash) + '&altchaData=' + encodeURIComponent(token), {
        method: 'POST', credentials: 'include', body: fd
      }).then(function (r) {
        mark(r.ok ? 't_evidence_upload_ok' : 't_evidence_upload_err', { status: r.status, count: keys.length, field: CANDIDATES[i] });
        if (r.ok) { try { localStorage.setItem('cxr_evidence_field', CANDIDATES[i]); } catch (e) {} return { uploaded: keys.length, status: r.status, field: CANDIDATES[i] }; }
        return attempt(i + 1);
      }, function () { return attempt(i + 1); });
    });
  }
  return attempt(0);
}

window.__cxr_register = function () {
  if (!__cxr_state) return;
  mark('t_register_open', {});
  var list = __cxr_state.list || [];
  var cols = list.map(function (r, i) { return statusColHtml(r, i, true); }).join('');
  var states = list.map(function (r) { return paidStateOf(r.paymentState); });
  var mixed = states.indexOf('paid') !== -1 && states.indexOf('unpaid') !== -1; // Paid/Unpaid
  __cxr_state.mixed = mixed;
  setHtml(headerHtml('register')
    + profileRowHtml()
    + deviceCardHtml(__cxr_state.info || {}, (__cxr_state.brand || ''), (__cxr_state.model || ''))
    + '<div class="cxr-card">' + statusHeadHtml(list) + '<div class="cxr-grid2">' + cols + '</div></div>'
    // Register card: Cloudflare Turnstile widget stays VISIBLE at card top, never hidden/closed.
    + '<div class="cxr-card"><h3>📝 Register</h3>'
    + '<div id="cxr-ts-slot"></div></div>'
    + '<div class="cxr-card"><h3><span style="background:#DBEAFE;color:#2456D6;border-radius:50%;padding:2px 9px">4</span> National ID</h3>'
    + '<div style="display:flex;gap:6px;align-items:flex-end"><div style="flex:0 0 58px">' + nidSelectHtml('f-nidState', 'State/Div.') + '</div>'
    + '<div style="flex:0 0 84px">' + nidSelectHtml('f-nidTownship', 'Township') + '</div>'
    + '<div style="flex:0 0 68px">' + nidSelectHtml('f-nidCitizenship', 'Citizenship') + '</div>'
    + '<div style="flex:1;min-width:104px;padding-right:10px;box-sizing:border-box"><div style="font-size:11px;font-weight:700;color:#64748B;margin-bottom:4px;white-space:nowrap;text-align:center">Register No</div>'
    + '<input id="f-nidRegNo" type="text" inputmode="numeric" style="width:100%;box-sizing:border-box;height:46px;padding:0 8px;border:1px solid #CBD5E1;border-radius:12px;font-size:15px;text-align:center"></div></div>'
    + '<input id="f-nationalId" type="hidden"></div>'
    + '<div class="cxr-card"><h3><span style="background:#DBEAFE;color:#2456D6;border-radius:50%;padding:2px 9px">5</span> Personal Info</h3>'
    + fieldHtml('f-fullName', 'Full Name *')
    + '<div style="font-size:12px;font-weight:700;color:#64748B;margin-bottom:4px">Birthday</div>'
    + '<div style="display:flex;gap:8px"><div style="flex:1">' + nidSelectHtml('f-birthDay', 'Day') + '</div>'
    + '<div style="flex:1.4">' + nidSelectHtml('f-birthMonth', 'Month') + '</div>'
    + '<div style="flex:1">' + fieldHtml('f-birthYear', 'Year') + '</div></div>'
    + '<input id="f-birthday" type="hidden">'
    + fieldHtml('f-address', 'Address *')
    + fieldHtml('f-email', 'Email', 'email')
    + fieldHtml('f-phone', 'Phone *', 'tel')
    + '<div style="display:flex;gap:8px"><div style="flex:1">' + selectHtml('f-region', 'Tax Office State') + '</div>'
    + '<div style="flex:1">' + selectHtml('f-taxOffice', 'Tax Office') + '</div></div>'
    + '<div id="f-err"></div></div>'
    + (mixed
      ? '<button class="cxr-btn" style="background:#FDECEC;border:2px solid #B3261E;color:#7F1D1D" onclick="__cxr_showEvidences()">Evidences</button>'
        + '<div class="cxr-card" id="cxr-evidence-card" style="display:none"><h3><span style="background:#DBEAFE;color:#2456D6;border-radius:50%;padding:2px 9px">6</span> Upload Evidences</h3>'
        + evidenceFieldHtml('imeiScreenshot', '*#06# screenshot')
        + evidenceFieldHtml('nrcFront', 'NRC - Front')
        + evidenceFieldHtml('nrcBack', 'NRC - Back')
        + '</div>'
        + '<button class="cxr-btn cxr-bp" onclick="__cxr_submitRegister()">Confirm &amp; Submit</button>'
      : '<button class="cxr-btn cxr-bp" onclick="__cxr_submitRegister()">Register &amp; Calculate</button>')
    + buttonsHtml() + creditHtml());
  initNidSelects((activeProfile() || {}).data || {});
  applyProfile();
  // save profile on any form input (values never logged)
  var root = document.getElementById('cxr-in');
  if (root) root.addEventListener('input', function () { persistProfile(); });
  var saved = (activeProfile() || {}).data || {};
  apiJSON('GET', '/openapi/API/backoffice/tax-region', null).then(function (r) {
    fillSelect('f-region', listOf(r.json), 'code', ['nameMm', 'nameEn', 'code']);
    if (saved.region) { setVal('f-region', saved.region); loadRegionLists(saved.region, saved); }
  }).catch(function () { fillSelect('f-region', [], 'code', []); });
  var reg = document.getElementById('f-region');
  reg.onchange = function () { if (reg.value) loadRegionLists(reg.value, {}); persistProfile(); };
  var __taxOfficeCache = window.__cxr_taxOfficeCache || (window.__cxr_taxOfficeCache = {});
  function loadRegionLists(code, restore) {
    var off = document.getElementById('f-taxOffice');
    if (__taxOfficeCache[code]) { fillSelect('f-taxOffice', __taxOfficeCache[code], 'officeCode', ['officeNameMm', 'officeNameEn', 'officeCode']); if (restore.taxOffice) setVal('f-taxOffice', restore.taxOffice); return; }
    if (off) off.innerHTML = '<option value="">Loading...</option>';
    apiJSON('GET', '/openapi/API/backoffice/tax-office?regionCode=' + encodeURIComponent(code), null).then(function (r) {
      __taxOfficeCache[code] = listOf(r.json);
      fillSelect('f-taxOffice', __taxOfficeCache[code], 'officeCode', ['officeNameMm', 'officeNameEn', 'officeCode']);
      if (restore.taxOffice) setVal('f-taxOffice', restore.taxOffice);
    }).catch(function () { if (off) off.innerHTML = '<option value="">-</option>'; });
  }
};
function formVal(id) { var el = document.getElementById(id); return el ? String(el.value || '').trim() : ''; }
window.__cxr_showEvidences = function () {
  var c = document.getElementById('cxr-evidence-card');
  if (c) { c.style.display = ''; c.scrollIntoView({ behavior: 'smooth' }); }
  mark('t_evidences_show', {});
};
function maskPersonal(s) {
  return String(s || '')
    .replace(/("(?:fullName|nationalId|birthday|phone|email|address|imei|imeis|applicantName|applicantPhone|applicantEmail|applicantAddress|applicantNationalId|applicantBirthday)"\s*:\s*")[^"]*(")/gi, '$1***$2')
    .replace(/\b\d{10,}\b/g, '***');
}
window.__cxr_submitRegister = function () {
  var nid = formVal('f-nationalId');
  if (formVal('f-nidState') && formVal('f-nidRegNo')) {
    nid = formVal('f-nidState') + '/' + formVal('f-nidTownship') + '(' + (formVal('f-nidCitizenship') || 'နိုင်') + ')' + formVal('f-nidRegNo');
    setVal('f-nationalId', nid);
  }
  var bday = formVal('f-birthday');
  if (formVal('f-birthYear') && formVal('f-birthMonth') && formVal('f-birthDay')) {
    bday = formVal('f-birthYear') + '-' + ('0' + formVal('f-birthMonth')).slice(-2) + '-' + ('0' + formVal('f-birthDay')).slice(-2);
    setVal('f-birthday', bday);
  }
  var offEl = document.getElementById('f-taxOffice');
  var offDiv = (offEl && offEl.selectedIndex >= 0 && offEl.options[offEl.selectedIndex])
    ? (offEl.options[offEl.selectedIndex].dataset.division || '') : '';
  persistProfile();
  var applicant = {
    id: null, requestId: null,
    taxpayerType: 'Individual',
    isForeigner: false,
    tin: null,
    fullName: formVal('f-fullName'), nationalId: nid,
    birthday: bday, phone: formVal('f-phone'),
    email: formVal('f-email') || null, address: formVal('f-address'),
    taxOfficeCode: formVal('f-taxOffice'), taxOfficeDivision: offDiv || null,
    regionCode: null, townshipCode: null, uin: null
  };
  var errEl = document.getElementById('f-err');
  if (!applicant.fullName || !applicant.nationalId || !applicant.birthday || !applicant.phone || !applicant.address || !applicant.taxOfficeCode) {
    if (errEl) errEl.innerHTML = '<div class="cxr-err">* ပါတဲ့ အကွက်တွေ အကုန် ဖြည့်ပါ</div>';
    return;
  }
  __cxr_state.applicant = applicant;
  mark('t_register_submit', {});
  showLoading('Register တင်နေ...');
  var body = { imeisList: [{ imeis: __cxr_state.imeis }], applicant: applicant };
  apiJSON('POST', '/openapi/API/IMEI/RegistrationRequest?source=' + ((__cxr_state && __cxr_state.mixed) ? 'ADDITIONAL_INDIVIDUAL' : 'LEGAL_INDIVIDUAL'), body).then(function (r) {
    var j = r.json || {};
    try { console.log('[CEIR] register-response status=' + r.status + ' body=' + maskPersonal(String(r.text || '').slice(0, 600))); } catch (e) {}
    if (!r.ok || j.HasError) throw new Error(j.ErrorMessage || ('Register API ' + r.status));
    var reg = j.Registry || {};
    __cxr_state.declarationId = reg.DeclarationID || reg.declarationId || '';
    __cxr_state.declarationHash = reg.DeclarationHash || reg.declarationHash || '';
    mark('t_register_ok', { has_hash: !!__cxr_state.declarationHash });
    setLoadMsg('Evidences upload နေ...');
    return uploadEvidences(__cxr_state.declarationHash).then(function () { renderDeclaration(reg); }, function () { renderDeclaration(reg); });
  }).catch(function (e) {
    mark('t_register_err', {});
    renderError('Register မရဘူး: ' + ((e && e.message) || e));
  });
};
function kvHtml(k, v) {
  return '<div class="cxr-kv"><span class="k">' + esc(k) + '</span><span class="v">' + esc(v == null || v === '' ? '—' : v) + '</span></div>';
}
function renderDeclaration(reg) {
  var did = reg.DeclarationID || reg.declarationId || '';
  var amt = reg.amount || reg.basePriceSum || '';
  __cxr_state.declarationId = did; __cxr_state.amount = amt;
  setHtml(headerHtml('declaration')
    + '<div class="cxr-card" style="background:#E8FAEE;border:2px solid #A7F3D0">'
    + '<h3>\uD83D\uDCB3 Declaration / Pay</h3>'
    + '<div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap"><span style="font-size:17px;color:#475569">' + esc(did) + '</span>'
    + '<button class="cxr-copy" style="background:#fff;border:2px solid #A7F3D0;color:#16A34A;padding:8px 18px;border-radius:12px" onclick="__cxr_copyDecl(this)">\uD83D\uDCCB Copy</button></div>'
    + '<div style="font-size:40px;font-weight:800;color:#16A34A;margin:14px 0">' + esc(amt) + ' MMK</div>'
    + '<div id="cxr-ts-slot"></div>'
    + '<button class="cxr-btn" style="background:#16A34A;color:#fff;font-size:17px" onclick="__cxr_pay(\'ird\')">Pay ' + esc(amt) + ' MMK \u2192</button>'
    + '<button class="cxr-btn" style="background:#FDECEC;border:2px solid #B3261E;color:#7F1D1D" onclick="__cxr_pay(\'kbzapp\')">KBZ Pay App</button>'
    + '<button class="cxr-btn" style="background:#EFF6FF;border:2px solid #2456D6;color:#2456D6" onclick="__cxr_pay(\'kbzqr\')">KBZPay QR</button>'
    + '</div>' + buttonsHtml() + creditHtml());
}
window.__cxr_copyDecl = function (btn) {
  try { Android.copyText(__cxr_state.declarationId || ''); } catch (e) {}
  btn.textContent = '\u2713 Copied';
  setTimeout(function () { btn.textContent = '\uD83D\uDCCB Copy'; }, 1500);
};
window.__cxr_pay = function (method) { method = method || 'ird';
  var hash = __cxr_state && __cxr_state.declarationHash;
  if (!hash) { renderError('Declaration hash မရှိ — Register ပြန်တင်ပါ'); return; }
  mark('t_pay_start', {});
  showLoading('Payment ပြင်နေ...');
  // Step 12: applicant for payment; fall back to form applicant if API shape differs.
  apiJSON('GET', '/openapi/API/request/applicant?declarationHash=' + encodeURIComponent(hash), null)
    .then(function (r) {
      var a = (r.json && (r.json.applicant || r.json)) || null;
      if (!a || !a.fullName) a = __cxr_state.applicant;
      a = a || {};
      return { id: a.id != null ? a.id : null, requestId: a.requestId != null ? a.requestId : null,
        taxpayerType: a.taxpayerType || 'Individual', isForeigner: !!a.isForeigner, tin: a.tin != null ? a.tin : null,
        nationalId: a.nationalId || null, fullName: a.fullName || null, birthday: a.birthday || null,
        address: a.address || null, email: a.email || null, phone: a.phone || null,
        regionCode: a.regionCode != null ? a.regionCode : null, townshipCode: a.townshipCode != null ? a.townshipCode : null,
        uin: a.uin != null ? a.uin : null, taxOfficeDivision: a.taxOfficeDivision || null, taxOfficeCode: a.taxOfficeCode || null };
    }, function () { return __cxr_state.applicant; })
    .then(function (applicant) {
      // Step 13: phub
      return apiCall('POST', '/openapi/API/phub/payment?declarationHash=' + encodeURIComponent(hash), applicant);
    })
    .then(function (r) {
      var text = r.text || '';
      try { console.log('[CEIR] phub-response status=' + r.status + ' body=' + maskPersonal(text).slice(0, 600)); } catch (e) {}
      if (/already PAID|already paid/i.test(text)) { renderPayResult('✅ Already PAID', ''); return null; }
      var m = text.match(/name=["']?EncryptedPayload["']?\s+value=["']([^"']+)["']/i);
      var payload = m ? m[1] : null;
      if (payload) { var ta = document.createElement('textarea'); ta.innerHTML = payload; payload = ta.value; }
      if (!payload) throw new Error('EncryptedPayload မတွေ့ (phub status ' + r.status + ')');
      mark('t_pay_phub_ok', {});
      if (method === 'ird') {
        try { Android.openIrdPortal(payload); } catch (e) { throw new Error('IRD portal မရ'); }
        mark('t_pay_ird_portal', {});
        return null;
      }
      setLoadMsg('IRD ပို့နေ...');
      // IRD submit via native bridge (cross-origin, smali submitToIrd shape)
      var irdText = '';
      try { irdText = Android.nativeIrd(payload); } catch (e) { throw new Error('IRD bridge မရ: ' + ((e && e.message) || e)); }
      var j = null; try { j = JSON.parse(irdText); } catch (e) {}
      var html = (j && j.text) || irdText || '';
      var pid = (html.match(/processId\s*=\s*["']([^"']+)["']/i) || html.match(/"processId":"([^"]+)"/) || [])[1] || '';
      var rid = (html.match(/irdReferenceId\s*=\s*["']([^"']+)["']/i) || [])[1] || '';
      var amt = (html.match(/"?amount"?\s*:\s*"?([0-9.]+)"?/i) || [])[1] || '';
      var tin = (html.match(/"?tin_number"?\s*:\s*"?([^",}]+)"?/i) || [])[1] || '';
      mark('t_pay_ird_ok', { has_process: !!pid, has_ref: !!rid });
      var type = (html.match(/"?type"?\s*:\s*"?([^",}]+)"?/i) || [])[1] || '';
      if (method === 'ird') {
        renderPayResult('🧾 IRD ရပြီ', kvHtml('Process ID', pid) + kvHtml('IRD reference', rid) + kvHtml('Amount', amt) + kvHtml('TIN', tin));
        return pollPayResult(0);
      }
      // KBZ exact dex flow: createKbzOrder -> redirectUrl -> getKbzToken -> kbzpay://
      setLoadMsg('KBZ Pay order ပြင်နေ...');
      var orderText = '';
      try { orderText = Android.nativeKbzOrder(pid, rid, amt, tin, type); } catch (e) { throw new Error('KBZ order bridge မရ'); }
      var oj = null; try { oj = JSON.parse(orderText); } catch (e) {}
      var obody = null; try { obody = JSON.parse((oj && oj.text) || '{}'); } catch (e) {}
      var redirectUrl = (obody && (obody.redirectUrl || (obody.data && obody.data.redirectUrl))) || '';
      if (!redirectUrl) throw new Error('KBZ redirectUrl မတွေ့');
      mark('t_kbz_order_ok', {});
      var tokenText = '';
      try { tokenText = Android.nativeKbzToken(redirectUrl); } catch (e) {}
      var tj = null; try { tj = JSON.parse(tokenText); } catch (e) {}
      var token = (tj && tj.token) || '';
      mark('t_kbz_token', { has_token: !!token });
      if (method === 'kbzapp') {
        var deep = 'kbzpay://pay?' + (token ? 'token=' + encodeURIComponent(token) : '');
        try { Android.openKbzPay(deep); } catch (e) {}
        renderPayResult('KBZ Pay App ဖွင့်ပြီ', kvHtml('Amount', amt) + '<div style="font-size:13px;color:#64748B">KBZ Pay မှာ ငွေချေပြီး ဒီနေရာ ပြန်လာပါ</div>');
      } else {
        renderPayResult('KBZPay QR', kvHtml('Amount', amt)
          + '<div style="border:2px dashed #2456D6;border-radius:14px;padding:18px;text-align:center;word-break:break-all;font-size:12px">'
          + esc(token ? ('kbzpay://pay?token=' + token) : redirectUrl) + '</div>'
          + '<div style="font-size:13px;color:#64748B;margin-top:8px">QR scan ချေရန် link — QR ပုံ တိတိကျကျ မပိတ်နိုင်သေး (UNKNOWN)</div>');
      }
      return pollPayResult(0);
    })
    .catch(function (e) {
      mark('t_pay_err', {});
      renderError('Pay မရဘူး: ' + ((e && e.message) || e));
    });
};
function renderPayResult(title, extraHtml) {
  setHtml(headerHtml('pay')
    + '<div class="cxr-card"><h3>' + esc(title) + '</h3>' + (extraHtml || '')
    + '<div id="cxr-pay-status"></div><div id="cxr-ts-slot"></div>'
    + '<button class="cxr-btn cxr-bp" onclick="__cxr_checkPay()">Payment status စစ်မယ်</button>'
    + '</div>' + buttonsHtml() + creditHtml());
}
window.__cxr_checkPay = function () { pollPayResult(0); };
function pollPayResult(n) {
  var hash = __cxr_state && __cxr_state.declarationHash;
  if (!hash) return Promise.resolve();
  return apiJSON('GET', '/openapi/API/phub/payment-check-result?declarationHash=' + encodeURIComponent(hash), null)
    .then(function (r) {
      var j = r.json || {};
      var st = (j.RequestStatus && (j.RequestStatus.BusinessState || j.RequestStatus.Status)) || j.BusinessState || j.status || '';
      var el = document.getElementById('cxr-pay-status');
      if (el) el.innerHTML = kvHtml('Payment status', st || ('HTTP ' + r.status));
      mark('t_pay_status', { status: String(st || r.status) });
      if (!/paid|approved/i.test(String(st)) && n < 5) {
        return sleep(10000).then(function () { return pollPayResult(n + 1); });
      }
    }).catch(function () {});
}

// ---------------- boot ----------------
hookTurnstile();
ensureOverlay();
showLoading('Loading...');

})();
