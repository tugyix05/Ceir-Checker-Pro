// ============================================================
// CEIR Checker App — content.js (v106b-based, headless)
// Turnstile per-action tokens → CEIR API → result HTML overlay
// Bridge: Android.onResult / onError / onProgress / copyText / goBack
// ============================================================
(function () {
'use strict';
(function () {
  var origLog = console.log;
  console.log = function () {
    var msg = Array.prototype.join.call(arguments, ' ');
    msg = msg.replace(/altchaData=[^&\s]+/g, 'altchaData=***').replace(/\b\d{15}\b/g, function (m) { return m.slice(0,2)+'**********'+m.slice(-3); });
    try { var __lg = JSON.parse(localStorage.getItem('__CEIR_V102_LOGS__') || '[]'); __lg.push({t:Date.now(),lvl:'log',msg:msg}); if (__lg.length>300) __lg=__lg.slice(-300); localStorage.setItem('__CEIR_V102_LOGS__', JSON.stringify(__lg)); } catch (e) {}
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
  try { var el = document.getElementById(id); if (el) { el.textContent = text; el.style.color = ok ? 'var(--chip-ok)' : 'var(--chip-warn)'; } } catch (e) {}
  try { if (typeof Android !== 'undefined' && Android.onPanelState) Android.onPanelState(id, text, !!ok); } catch (e) {}
}


// ---- vc17 ext-exact helpers (70-item logic; phone layout freeze) ----
function lsGet(k){try{return localStorage.getItem(k);}catch(e){return null;}}
function lsSet(k,v){try{localStorage.setItem(k,v);}catch(e){}}
function lsDel(k){try{localStorage.removeItem(k);}catch(e){}}
function toEngDigits(x){var m={'၀':'0','၁':'1','၂':'2','၃':'3','၄':'4','၅':'5','၆':'6','၇':'7','၈':'8','၉':'9'};return String(x==null?'':x).replace(/[၀-၉]/g,function(c){return m[c];});}
var TAX_STATES=[{name:'Kachin',mm:'ကချင်',code:'MMR001'},{name:'Kayah',mm:'ကယား',code:'MMR002'},{name:'Kayin',mm:'ကရင်',code:'MMR003'},{name:'Chin',mm:'ချင်း',code:'MMR004'},{name:'Sagaing',mm:'စစ်ကိုင်း',code:'MMR005'},{name:'Tanintharyi',mm:'တနင်္သာရီ',code:'MMR006'},{name:'Magway',mm:'မကွေး',code:'MMR009'},{name:'Mandalay',mm:'မန္တလေး',code:'MMR010'},{name:'Mon',mm:'မွန်',code:'MMR011'},{name:'Rakhine',mm:'ရခိုင်',code:'MMR012'},{name:'Yangon',mm:'ရန်ကုန်',code:'MMR013'},{name:'Ayeyarwady',mm:'ဧရာဝတီ',code:'MMR017'},{name:'Bago',mm:'ပဲခူး',code:'MMR111'},{name:'Shan',mm:'ရှမ်း',code:'MMR222'},{name:'Nay Pyi Taw',mm:'နေပြည်တော်',code:'MMR018'}];
function taxDivisionFor(it){
  if(!it)return '';
  var c=String(it.code||it.regionCode||'');
  if(/^MMR\d+$/.test(c)){for(var i=0;i<TAX_STATES.length;i++)if(TAX_STATES[i].code===c)return c;}
  var en=String(it.nameEn||it.name||'').toLowerCase(), mm=String(it.nameMm||'');
  for(var j=0;j<TAX_STATES.length;j++){var t=TAX_STATES[j];
    if(en && (en.indexOf(t.name.toLowerCase())!==-1 || t.name.toLowerCase().indexOf(en)!==-1))return t.code;
    if(mm && mm.indexOf(t.mm)!==-1)return t.code;}
  return '';
}
function parseImeis(a,b){
  var seen={},out=[];
  [a,b].forEach(function(x){var ms=String(x||'').match(/\d{15}/g)||[];ms.forEach(function(m){if(!seen[m]&&out.length<2){seen[m]=1;out.push(m);}});});
  return out;
}
function savePaystate(){try{if(__cxr_state&&__cxr_state.declarationHash)lsSet('__CEIR_V108_PAYSTATE__',JSON.stringify({declarationId:__cxr_state.declarationId,declarationHash:__cxr_state.declarationHash,amount:__cxr_state.amount,currency:__cxr_state.currency,applicant:__cxr_state.applicant,imeis:__cxr_state.imeis,mixed:!!__cxr_state.mixed,expiry:__cxr_state.expiry||'',collectingSum:__cxr_state.collectingSum||null,basePriceSum:__cxr_state.basePriceSum!=null?__cxr_state.basePriceSum:null,idCheckAt:__cxr_state.idCheckAt||0,fromIdCheck:!!(__cxr_state.applicant&&__cxr_state.applicant.fromIdCheck),savedAt:Date.now()}));}catch(e){}}
function loadPaystate(){try{var j=JSON.parse(lsGet('__CEIR_V108_PAYSTATE__')||'null');if(j&&j.declarationHash&&Date.now()-(j.savedAt||0)<24*3600*1000)return j;if(j)lsDel('__CEIR_V108_PAYSTATE__');}catch(e){}return null;}
var __clearanceWarmupP = null;
function clearanceWarmup(){
  // dex-style: warm-up ONCE at session start only, never per action.
  // Skip if cf_clearance cookie present or page title is not a challenge.
  // Any failure/timeout still continues (never blocks, never rejects).
  if (__clearanceWarmupP) return __clearanceWarmupP;
  __clearanceWarmupP = new Promise(function(resolve){
    try{
      var hasCookie=false;
      try{hasCookie=!!(typeof Android!=='undefined'&&Android.cookiePresent&&Android.cookiePresent());}catch(e){}
      if(hasCookie){console.log('[CEIR] clearance warmup skip: cf_clearance present');resolve(true);return;}
      var title=''; try{title=String(document.title||'');}catch(e){}
      if(!/just a moment|attention required/i.test(title)){console.log('[CEIR] clearance warmup skip: title not challenge');resolve(true);return;}
      var t0=Date.now();
      (function poll(){var ok=false;try{ok=!!(typeof Android!=='undefined'&&Android.cookiePresent&&Android.cookiePresent());}catch(e){}
        if(ok){console.log('[CEIR] clearance warmup ok');resolve(true);return;}
        if(Date.now()-t0>=10000){console.log('[CEIR] clearance warmup timeout, continue');resolve(false);return;}
        setTimeout(poll,500);})();
    }catch(e){console.log('[CEIR] clearance warmup fail, continue');resolve(false);}
  });
  return __clearanceWarmupP;
}
function isChallengeHtml(t){return /just a moment|cf-chl|challenge-platform|attention required/i.test(String(t||''));}
var __busy={};
function busyBtn(btn,label){if(!btn)return function(){};var old=btn.textContent;btn.disabled=true;if(label)btn.textContent=label;
  return function(){btn.disabled=false;btn.textContent=old;};}
function inlineError(elId,msg,retryFn){
  var el=document.getElementById(elId);if(!el)return false;
  el.innerHTML='<div class="cxr-err">⚠️ '+esc(msg)+'</div>'
    +(retryFn?'<button class="cxr-btn cxr-bp" onclick="'+retryFn+'">↻ ပြန်စမ်း (Retry)</button>':'');
  try{el.scrollIntoView({behavior:'smooth'});}catch(e){}
  return true;
}
var TS_ACTIONS = {
  'VerifyNonInteractive': 'verify-device',
  'IMEI/Verify': 'verify-imei',
  'personal-device-info': 'device-data',
  'same-device': 'same-device',
  'RegistrationRequest': 'register-request',
  'phub/payment': 'payment-hub',
  'request/applicant': 'applicant',
  'imei-unpaid-request': 'check-unpaid',
  'backoffice/tax-region': 'tax-office-state-list',
  'backoffice/tax-office': 'tax-office-list',
    'Filters/document-type': 'document-type-list',
  'declaration-file': 'update-evidence',
  'RegistrationStatus': 'application',
  'Filters/township': 'township-list'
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
              var own=false;try{own=!!(el&&(el.getAttribute&&el.getAttribute('data-ext-widget')==='1'||(el.closest&&el.closest('#cxr-root'))));}catch(e2){}
              if(!own){var ha = String(opts.action || '_any');
              HOOKED_KEYS[ha] = String(opts.sitekey).replace(/^["']|["']$/g,'');
              try{var ni=JSON.parse(lsGet('__CEIR_V107_SITEKEY_NI__')||'{}');ni[ha]=HOOKED_KEYS[ha];lsSet('__CEIR_V107_SITEKEY_NI__',JSON.stringify(ni));}catch(e3){}
              console.log('[CEIR] sitekey hooked action='+ha);}
            }
          } catch (e) {}
          return origRender.call(window.turnstile, el, opts);
        };
      }
      if (tries > 30) clearInterval(iv);
    }, 1000);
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
  // vc45 dex exact: hardcoded keys only (verify-imei vs everything else).
  // No hook/cache/DOM/sitekey override.
  var hc = (action && SITEKEYS[action]) || DEFAULT_SITEKEY;
  console.log('[CEIR] sitekey src=hardcoded:' + (action || '?'));
  return Promise.resolve(hc);
}
// vc47 dex items 1+2: token mint moved to native fresh WebView per
// token (offscreen 320x200dp, alpha 0.01, translationX -10000,
// check-status page, serial queue, destroyed after). Panel page no
// longer loads api.js or renders a widget; api.js dex loading,
// appearance/execution and 40s timeout now run in the fresh page
// (TurnstileTokenProvider). ensureTurnstile kept as call-site gate.
function ensureTurnstile() {
  try { progress('Turnstile loading...'); } catch (e) {}
  try { setLoadMsg('Turnstile loading...'); } catch (e) {}
  console.log('[CEIR] stage: turnstile-native-fresh');
  return Promise.resolve(true);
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
var tsPreTokenByKey = {}; // dex render-execution pre-solve cache (application)
var tsUsedTokenByKey = {}; // single-use: never hand out same token twice
var tsHealRefresh = {};
var tsFreshByKey = {}; // vc43 dex flow: freshly rendered widget already solving (render) / awaiting execute (device-data)
function tsAppearance(action) { return action === 'device-data' ? 'interaction-only' : 'always'; }
function tsExecution(action) { return action === 'device-data' ? 'execute' : 'render'; }
var tokenQueue = Promise.resolve();
var __ensureInFlight = {};
var __widgetFailAt = {};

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
  delete tsPreTokenByKey[k];
  delete tsFreshByKey[k];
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
// vc53 visible widget status in the 5.5 slots (Check loading / Register
// top+Evidences / Pay / ID check). The solving widget itself is the native
// mint WebView, shown in the dex-form dialog at 6s/interactive; slots show
// live status only — no panel api.js, no double-mint, single-use kept.
function isCheckAction(action) { return action === 'verify-device' || action === 'device-data'; }
function tsSlotStatus(state, action) {
  // vc56: check-only status; non-check slot holds real widget, never wipe/cover it
  if (!isCheckAction(String(action || '').split('#')[0])) return;
  try {
    var slots = document.querySelectorAll('[id="cxr-ts-slot"]');
    var txt = state === 'ok' ? '\u2713 Turnstile \u1000\u103c\u100a\u103a\u1015\u103c\u102e\u1038'
      : state === 'err' ? 'Turnstile error \u2014 Retry'
      : 'Cloudflare Turnstile \u1016\u103c\u1031\u1014\u1031\u1010\u101a\u103a\u2026 checkbox \u1015\u1031\u102b\u103a\u101b\u1004\u103a \u1014\u103e\u102c\u1015\u103a\u1015\u1031\u1038\u1015\u102b';
    for (var i = 0; i < slots.length; i++) {
      slots[i].innerHTML = '<div class="cxr-ts-status" style="border:1.5px dashed #F59E0B;border-radius:12px;padding:12px;text-align:center;font-size:13px;font-weight:700">' + txt + '</div>';
    }
  } catch (e) {}
}
function ensureWidgetSlot(action, slot) {
  // vc56: check = native status exact; non-check = real widget in slot
  if (isCheckAction(action)) { tsSlotStatus('solving', action); return Promise.resolve(true); }
  return ensureWidgetSlotPanel(action, slot);
}

// vc56: Register/Pay/ID real widget in slot, 5.5 form. Check stays native.
var TS_API_URL = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
function tsScriptCount() {
  try { return document.querySelectorAll('script[src*="challenges.cloudflare.com/turnstile"]').length; } catch (e) { return 0; }
}
function loadPanelTurnstile() {
  return new Promise(function (resolve) {
    if (window.turnstile && window.turnstile.render) { resolve(true); return; }
    if (!window._turnstileInjectedForAction && tsScriptCount() === 0) {
      window._turnstileInjectedForAction = true;
      try {
        var sc = document.createElement('script');
        sc.src = TS_API_URL; sc.async = true;
        document.head.appendChild(sc);
      } catch (e) {}
    }
    var polls = 0;
    var iv = setInterval(function () {
      polls++;
      if (window.turnstile && window.turnstile.render) { clearInterval(iv); resolve(true); }
      else if (polls > 480) { clearInterval(iv); window._turnstileInjectedForAction = false; resolve(false); }
    }, 250);
  });
}
function ensureWidgetSlotPanel(action, slot) {
  var k = wkey(action, slot);
  if (__ensureInFlight[k]) return __ensureInFlight[k];
  var p = ensureWidgetSlotInner(action, slot);
  __ensureInFlight[k] = p;
  p.then(function(ok){ delete __ensureInFlight[k]; if(!ok) __widgetFailAt[k]=Date.now(); }, function(){ delete __ensureInFlight[k]; __widgetFailAt[k]=Date.now(); });
  return p;
}
function ensureWidgetSlotInner(action, slot) {
  var k = wkey(action, slot);
  return loadPanelTurnstile().then(function (ready) {
    if (!ready) return false;
    return new Promise(function (resolve) {
    if (tsWidgets[k] != null) {
      var h0 = tsHolders[k]; var slot0 = document.getElementById('cxr-ts-slot');
      if (h0 && h0.isConnected && (!slot0 || h0.parentNode === slot0)) { resolve(true); return; }
      forgetWidgetSlot(action, slot);
    }
    var cool = __widgetFailAt[k] && (Date.now() - __widgetFailAt[k] < 60000);
    var start = (cool ? sleep(1000) : Promise.resolve()).then(function(){ return tsHealRefresh[k]
      ? waitHookedKey(action, 5000).then(function () { tsHealRefresh[k] = false; })
      : Promise.resolve(); });
    start.then(function () { return findSitekeyAsync(action); }).then(function (key) {
      if (!key) { resolve(false); return; }
      for (var ok2 in tsWidgets) { if (ok2 !== k) { var p2 = ok2.split('#'); forgetWidgetSlot(p2[0], parseInt(p2[1] || '0', 10)); } }
      var slotEl = document.getElementById('cxr-ts-slot');
      if (!slotEl) { resolve(false); return; }
      var holder = document.createElement('div');
      holder.style.cssText = 'width:300px;max-width:100%;min-height:65px;height:auto;margin:0 auto;display:flex;align-items:center;justify-content:center;';
      holder.setAttribute('data-ext-widget', '1');
      slotEl.appendChild(holder);
      mark('t_widget_render', { widget_id: k, action: action, creator: 'panel', rect_w: 320, rect_h: 200, appearance: tsAppearance(action), execution: tsExecution(action), sitekey_src: 'per-action' });
      tsHolders[k] = holder;
      try {
        var wid = window.turnstile.render(holder, {
          sitekey: key, action: action,
          theme: (window.__cxr_isDark && window.__cxr_isDark()) ? 'dark' : 'light', appearance: tsAppearance(action), execution: tsExecution(action), size: 'normal',
          callback: function (t) { try { setLoadMsg(''); } catch (e) {} mark('t_token_ok', { widget_id: k, token_len: String(t||'').length }); setChip('cxr-chip-ts', '✓ Turnstile', true); var r = tsPendingByKey[k]; tsPendingByKey[k] = null; if (r) r(t); else if (action === 'application' && t && tsUsedTokenByKey[k] !== t) { tsPreTokenByKey[k] = { token: t, at: Date.now() }; mark('t_idcheck_token_ready', {}); } },
          'before-interactive-callback': function () {
            console.log('[CEIR] turnstile interaction needed action=' + action + ' slot=' + slot);
            mark('t_clearance_tap', { required: false, widget_id: k, note: 'turnstile-manual' });
            try { setLoadMsg('အပေါ်က checkbox ကို နှိပ်ပေးပါ'); progress('Turnstile နှိပ်ပေးပါ'); setChip('cxr-chip-ts', 'Turnstile နှိပ်ပေးပါ', false); } catch (e) {}
            try { var slotEl2=document.getElementById('cxr-ts-slot'); if(slotEl2) slotEl2.scrollIntoView({behavior:'smooth'}); } catch(e) {} if (tsExtendByKey[k]) tsExtendByKey[k]();
          },
          'after-interactive-callback': function () { console.log('[CEIR] turnstile interaction done action=' + action); try { progress(action); setLoadMsg(action + '...'); } catch (e) {} },
          'error-callback': function (code) { console.log('[CEIR] turnstile error action=' + action + ' code=' + code); mark('t_token_err', { widget_id: k, code: String(code) }); var r = tsPendingByKey[k]; tsPendingByKey[k] = null; if (r) r(null, code); },
          'timeout-callback': function () { console.log('[CEIR] turnstile timeout-callback action=' + action); mark('t_token_err', { widget_id: k, code: 'timeout-callback' }); var r2 = tsPendingByKey[k]; tsPendingByKey[k] = null; if (r2) r2(null, 'timeout'); },
          'expired-callback': function () { console.log('[CEIR] turnstile expired action=' + action); mark('t_token_expired', { widget_id: k }); delete tsPreTokenByKey[k]; try { var wid2 = tsWidgets[k]; if (wid2 != null) window.turnstile.reset(wid2); } catch (e) {} }
        });
        tsWidgets[k] = wid;
        tsFreshByKey[k] = true;
        mark('t_widget_ready', { widget_id: k, ready: true });
        resolve(true);
      } catch (e) { console.log('[CEIR] marker render-error action=' + action + ' err=' + ((e&&e.message)||e)); resolve(false); }
    });
    });
  });
}
function tokenForSlot(action, slot) {
  var k = wkey(action, slot);
  var stalePre = false;
  if (action === 'application') {
    var pre = tsPreTokenByKey[k];
    if (pre && pre.token && Date.now() - pre.at < 290000 && tsUsedTokenByKey[k] !== pre.token) {
      delete tsPreTokenByKey[k];
      tsUsedTokenByKey[k] = pre.token;
      try { setLoadMsg(''); } catch (e) {}
      mark('t_idcheck_token_use', { pre: true });
      return Promise.resolve(pre.token);
    }
    if (pre) stalePre = true;
    delete tsPreTokenByKey[k];
  }
  // vc56 stale fix: getResponse only for fresh application pre-solve;
  // expired pre-token/evidence old token never handed out again.
  if (action === 'application' && !stalePre) {
    var wid0 = tsWidgets[k];
    if (wid0 != null && window.turnstile && window.turnstile.getResponse) {
      try { var g0 = window.turnstile.getResponse(wid0) || '';
        if (g0 && g0.length > 20 && tsUsedTokenByKey[k] !== g0) { tsUsedTokenByKey[k] = g0; mark('t_idcheck_token_use', { pre: true, solved: true }); try { setLoadMsg(''); } catch (e) {} return Promise.resolve(g0); }
      } catch (e) {}
    }
  }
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
    armTimeout(120000);
    var iv6 = setTimeout(function () { if (!done) mark('t_6s_no_token', { widget_id: k, interactive_check: true }); }, 6000);
    tsExtendByKey[k] = function () {};
    var baseline = '';
    try { baseline = (window.turnstile.getResponse && window.turnstile.getResponse(wid)) || ''; } catch (e) {}
    var iv = setInterval(function () {
      if (done) return;
      try {
        var g = (window.turnstile && window.turnstile.getResponse)
          ? window.turnstile.getResponse(wid) : '';
        if (g && g.length > 20 && g !== baseline && tsUsedTokenByKey[k] !== g) {
          console.log('[CEIR] token-poll-hit action=' + action + ' slot=' + slot);
          finish(g);
        }
      } catch (e) {}
    }, 500);
    function finish(t, err) {
      if (done) return; done = true; clearTimeout(to); clearTimeout(iv6); clearInterval(iv); tsExtendByKey[k] = null;
      tsPendingByKey[k] = null;
      if (!err && t) { tsUsedTokenByKey[k] = t; try { setLoadMsg(''); } catch (e) {} }
      if (err) reject(err); else resolve(t);
    }
    tsPendingByKey[k] = function (t, code) {
      if (t) finish(t); else finish(null, new Error('turnstile error' + (code ? ' code=' + code : '')));
    };
    var freshWidget = !!tsFreshByKey[k]; delete tsFreshByKey[k];
    if (action === 'application') mark('t_idcheck_token_use', { pre: false });
    if (!freshWidget) {
      try { window.turnstile.reset(wid); } catch (e) {}
    }
  });
}
var __tsNativePending = {};
var __tsNativeSeq = 0;
window.__cxr_tsNativeResult = function (reqId, token, err) {
  var p = __tsNativePending[reqId];
  if (!p) return;
  delete __tsNativePending[reqId];
  if (p.guard) clearTimeout(p.guard);
  if (token) {
    if (tsUsedTokenByKey[p.k] === token) { p.reject(new Error('turnstile error code=duplicate-token')); return; }
    tsUsedTokenByKey[p.k] = token;
    try { setLoadMsg(''); } catch (e) {}
    tsSlotStatus('ok', p.k);
    setChip('cxr-chip-ts', '\u2713 Turnstile', true);
    p.resolve(token);
  } else {
    tsSlotStatus('err', p.k);
    p.reject(new Error(err === 'timeout' ? 'token timeout (' + p.k + ')' : 'turnstile error' + (err ? ' code=' + err : '')));
  }
};
function freshTokenSlot(action, slot) {
  if (!isCheckAction(action)) {
    try { if (typeof Android !== 'undefined' && Android.onChecking) Android.onChecking(true); } catch (e) {}
    var __panelP = ensureWidgetSlotPanel(action, slot).then(function (ok) {
      if (!ok) throw new Error('widget \u1019\u101b (' + wkey(action, slot) + ')');
      return tokenForSlot(action, slot);
    });
    return __panelP.then(function (t) {
      try { if (typeof Android !== 'undefined' && Android.onChecking) Android.onChecking(false); } catch (e) {}
      return t;
    }, function (e) {
      try { if (typeof Android !== 'undefined' && Android.onChecking) Android.onChecking(false); } catch (e2) {}
      throw e;
    });
  }
  // vc47: one fresh native WebView per token; native queue is the
  // serial mutex, so parallel slots mint one at a time (dex form).
  var k = wkey(action, slot);
  return findSitekeyAsync(action).then(function (key) {
    return new Promise(function (resolve, reject) {
      if (typeof Android === 'undefined' || !Android.mintTurnstileToken) {
        reject(new Error('widget \u1019\u101b (' + k + ')'));
        return;
      }
      var reqId = 'ts' + (++__tsNativeSeq);
      var entry = { k: k, resolve: resolve, reject: reject, guard: null };
      // Safety guard only: native watchdog (150s vc50 diagnostic) normally answers
      // first; this keeps the promise from hanging if bridge is lost.
      entry.guard = setTimeout(function () {
        if (__tsNativePending[reqId] === entry) {
          delete __tsNativePending[reqId];
          mark('t_token_err', { widget_id: k, code: 'bridge-timeout' });
          reject(new Error('token timeout (' + k + ')'));
        }
      }, 570000); // vc51: 2 attempts x (api 120s + token 120s) + margin
      __tsNativePending[reqId] = entry;
      tsSlotStatus('solving', action);
      mark('t_native_mint', { widget_id: k, action: action, appearance: tsAppearance(action), execution: tsExecution(action) });
      try {
        Android.mintTurnstileToken(reqId, action, key, tsAppearance(action), tsExecution(action),
          !!(window.__cxr_isDark && window.__cxr_isDark()));
      } catch (e) {
        delete __tsNativePending[reqId];
        clearTimeout(entry.guard);
        reject(e);
      }
    });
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
  return Math.floor(Math.min(800 * Math.pow(2, attempt - 1), 16000) * (0.5 + Math.random()));
}

// CEIR API same-origin fetch inside WebView; fresh Turnstile token per call, never logged.
function apiFetch(method, path, token, body) {
  // PANEL FIX: verify from INSIDE the WebView (same-origin fetch,
  // credentials included) so the cf_clearance cookie issued to this
  // WebView session is attached by the browser itself. The old native
  var cookiePresent = false;
  try { cookiePresent = !!(typeof Android !== 'undefined' && Android.cookiePresent && Android.cookiePresent()); } catch (e) {}
  mark('t_verify_start', { sent_by: 'panel-webview', endpoint: String(path).split('?')[0], ts_action: actionForEndpoint(path), cookie_present: cookiePresent });
  var sep = path.indexOf('?') !== -1 ? '&' : '?';
  var url = API_BASE + path + sep + 'altchaData=' + encodeURIComponent(token);
  // vc52: 60s AbortController timeout; a hung fetch must not hang the check
  var __ctl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
  var __abortT = __ctl ? setTimeout(function () { try { __ctl.abort(); } catch (e) {} }, 60000) : null;
  try { if (typeof Android !== 'undefined' && Android.onChecking) Android.onChecking(true); } catch (e) {}
  function __doneChecking() {
    if (__abortT) { clearTimeout(__abortT); __abortT = null; }
    try { if (typeof Android !== 'undefined' && Android.onChecking) Android.onChecking(false); } catch (e) {}
  }
  return fetch(url, {
    method: method,
    credentials: 'include',
    signal: __ctl ? __ctl.signal : undefined,
    headers: { 'Content-Type': 'application/json', 'Accept': 'application/json, text/plain, */*' },
    body: method === 'POST' ? JSON.stringify(body || []) : undefined
  }).then(function (r) {
    return r.text().then(function (text) {
      __doneChecking();
      mark(r.ok ? 't_verify_ok' : 't_verify_err', { sent_by: 'panel-webview', status: r.status, endpoint: String(path).split('?')[0], ts_action: actionForEndpoint(path), cookie_present: cookiePresent });
      console.log('[CEIR] marker api-response path=' + String(path).split('?')[0] + ' status=' + r.status + ' cookie_present=' + cookiePresent);
      return { status: r.status, ok: r.ok, statusText: '', text: text || '', path: path };
    });
  }).catch(function (e) {
    __doneChecking();
    var __timedOut = !!(e && (e.name === 'AbortError' || /abort/i.test(String(e.message || e))));
    mark('t_verify_err', { sent_by: 'panel-webview', status: 0, endpoint: String(path).split('?')[0], ts_action: actionForEndpoint(path), cookie_present: cookiePresent });
    return { status: 0, ok: false, statusText: __timedOut ? 'fetch timeout' : 'fetch error', text: 'fetch failed: ' + ((e && e.message) || e), path: path };
  });
}

function mintTokenRetry(act, tries) {
  tries = tries || 3;
  function go(n) {
    return freshTokenQueued(act).catch(function (te) {
      if (n < tries) { if (n === 2) { try { healWidgetSlot(act, 0); } catch (e) {} }
        return sleep(backoffMs(n)).then(function () { return go(n + 1); }); }
      throw te;
    });
  }
  return go(1);
}
function apiCall(method, path, body, preTokenP, mintTries) {
  var act = actionForEndpoint(path);
  function attempt(n, challengeRetried, fetchRetried) {
    var tokP = (n === 1 && preTokenP)
      ? preTokenP.then(function (t) { return t ? t : mintTokenRetry(act, mintTries || 3); })
      : mintTokenRetry(act, mintTries || 3);
    return tokP.then(function (token) {
      if (!token) throw new Error('token empty (' + act + ')');
      console.log('[CEIR] token ok action=' + act + ' len=' + String(token).length);
      return apiFetch(method, path, token, body);
    }).then(function (res) {
      // vc53 register double-send guard: RegistrationRequest POST with
      // status0/abort may already be accepted server-side — never resend.
      if (res.status === 0 && /RegistrationRequest/.test(path)) {
        console.log('[CEIR] register uncertain no-resend status=0');
        res.statusText = 'register uncertain — no resend';
        return res;
      }
      // vc52: fetch fail/timeout -> retry once, attempt() mints a FRESH token (single-use)
      if (res.status === 0 && !fetchRetried) {
        console.log('[CEIR] fetch fail/timeout, fresh-token retry once');
        return sleep(backoffMs(n)).then(function () { return attempt(n + 1, challengeRetried, true); });
      }
      if (/captcha failed/i.test(res.text) && n < 3) return sleep(backoffMs(n)).then(function () { return attempt(n + 1, challengeRetried, fetchRetried); });
      if ((isChallengeHtml(res.text) || res.status === 403) && !challengeRetried && !/EncryptedPayload/i.test(res.text || '')) {
        console.log('[CEIR] challenge/403, fresh-token retry once status=' + res.status);
        return sleep(backoffMs(n)).then(function () { return attempt(n + 1, true, fetchRetried); });
      }
      return res;
    });
  }
  return attempt(1, false);
}
function apiJSON(method, path, body, preTokenP, mintTries) {
  return apiCall(method, path, body, preTokenP, mintTries).then(function (r) {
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
var __tacFailLatch = {};
function tacLookup(imei) {
  var key = String(imei || '').replace(/\D/g, '').slice(0, 8);
  if (!/^\d{8}$/.test(key)) return null;
  if (__tacFailLatch[key]) return null;
  try {
    if (typeof Android !== 'undefined' && Android.tacLookup) {
      var j = JSON.parse(Android.tacLookup(key));
      var brand = (j && (j.brand || j.name || j.manufacturer)) || '';
      var model = (j && (j.model || j.device || j.name)) || '';
      if (brand || model) return { brand: String(brand), model: String(model) };
      __tacFailLatch[key] = 1;
    }
  } catch (e) {
    __tacFailLatch[key] = 1;
    console.log('[CEIR] tacLookup bridge failed: ' + ((e && e.message) || e));
  }
  return null;
}
function tacForResult(r, info) {
  var t = tacLookup((r && (r.tac || r.IMEI)) || '');
  if (t) return { brand: t.brand, model: t.model, src: 'tac' };
  info = info || {};
  return { brand: info.gsmaBrandName || '', model: info.gsmaModelName || '', src: 'gsma' };
}

// ---------------- helpers ----------------
function esc(s) {
  return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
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
  return badge(ps ? String(ps).toLowerCase() : '?', 'blue');
}
function blockBadge(bs) {
  var s = String(bs || '').toLowerCase();
  if (s.indexOf('unblock') !== -1 || s.indexOf('allow') !== -1) return badge('✓ Allowed', 'green');
  if (s.indexOf('block') !== -1) return badge('✗ Blocked', 'red');
  return badge(bs ? s : '?', 'blue');
}
function isPaidResult(r) {
  // Paid-status ground truth is paymentState from single IMEI/Verify.
  // Paid devices return "ACCUMULATION" (verified 2026-09-30), not "PAID".
  // blockState UNBLOCKED alone must NOT classify as paid.
  var st = paidStateOf(r.paymentState);
  if (st !== 'unknown') return st === 'paid';
  var bs = String(r.blockState || '').toLowerCase();
  return bs.indexOf('unblock') !== -1 || bs.indexOf('allow') !== -1;
}
function paidCountOf(list) { return list.filter(isPaidResult).length; }
function sortUnpaidFirst(list) {
  return list.slice().sort(function (a, b) { return (isPaidResult(a) ? 1 : 0) - (isPaidResult(b) ? 1 : 0); });
}
function verifyAll(imeis, attemptNo, challengeRetried, fetchRetried) {
  attemptNo = attemptNo || 1;
  return freshTokenSlot('verify-device', 0).then(function (token) {
    if (!token) throw new Error('token empty (verify-device)');
    console.log('[CEIR] token ok action=verify-device len=' + String(token).length);
    return apiFetch('POST', '/openapi/API/IMEI/VerifyNonInteractive', token, imeis.map(String));
  }).then(function (r) {
    // vc52: verify fetch fail/timeout -> retry once with FRESH token (single-use)
    if (r.status === 0 && !fetchRetried) {
      console.log('[CEIR] stage: verify fetch fail/timeout, fresh-token retry once');
      return sleep(backoffMs(attemptNo)).then(function () { return verifyAll(imeis, attemptNo, challengeRetried, true); });
    }
    if (/captcha failed/i.test(r.text) && attemptNo < 3) {
      console.log('[CEIR] stage: verify-retry n=' + attemptNo);
      return sleep(backoffMs(attemptNo)).then(function () { return verifyAll(imeis, attemptNo + 1, challengeRetried, fetchRetried); });
    }
    if ((isChallengeHtml(r.text) || r.status === 403) && !challengeRetried) {
      console.log('[CEIR] verify challenge/403, fresh-token retry once status=' + r.status);
      return sleep(backoffMs(attemptNo)).then(function () { return verifyAll(imeis, attemptNo, true, fetchRetried); });
    }
    if (!r.ok) {
      var err = new Error(r.status === 403 ? 'API 403 — clearance/Turnstile စစ်ပါ' : 'API ' + r.status);
      throw err;
    }
    var data = null; try { data = JSON.parse(r.text); } catch (e) {}
    var list = (data && data.IMEI_CHECK_LIST) || [];
    if (!list.length) throw new Error('IMEI မတွေ့ (empty list)');
    var out = imeis.map(function (im, i) {
      var hit = null;
      list.forEach(function (x) { if (String(x.IMEI || '') === String(im)) hit = x; });
      return hit || list[i] || null;
    });
    if (out.indexOf(null) !== -1) throw new Error('IMEI မတွေ့ (missing result)');
    console.log('[CEIR] stage: verify-ok n=' + out.length);
    return out;
  }).catch(function (e) {
    var msg = (e && e.message) || '';
    // dex exact: token error = one attempt, no auto retry; user Retry button.
    throw e;
  });
}
function verifyEachSingle(imeis) {
  progress('Verifying ' + imeis.length + ' IMEI(s)...');
  setLoadMsg('Verifying IMEI(s)...');
  console.log('[CEIR] stage: verify-start n=' + imeis.length);
  return verifyAll(imeis, 1).then(function (list) { console.log('[CEIR] stage: verify-done'); return list; });
}
function progress(m) { if (window.__cxr_idMode) return; try { Android.onProgress(m); } catch (e) {} }
function shortImei(im) {
  return im && im.length >= 15 ? im.slice(0, 8) + ' ' + im.slice(8) : (im || '');
}

// ---------------- overlay UI ----------------
var CSS = ''
+ '.cxr{--bg1:#F4F7FD;--bg2:#E8EEF9;--card:#FFFFFF;--text:#111827;--muted:#64748B;--border:#E2E8F0;--border2:#CBD5E1;--input-bg:#FFFFFF;--input-bg2:#F8FAFC;--accent:#2456D6;--gold:#B8860B;--chip-bg:#FFFBEB;--chip-border:#FDE68A;--chip-text:#92400E;--chip-ok:#137333;--chip-warn:#8A6100;--green-bg:#E7F6EC;--green-text:#137333;--red-bg:#FDECEC;--red-text:#B3261E;--red-border:#F3B8B3;--blue-bg:#DBEAFE;--blue-text:#1E40AF;--paid-bg:#E7F6EC;--err-bg:#FDECEC;--pay-bg:#E8FAEE;--pay-border:#A7F3D0;--amount:#16A34A;--decl-id:#475569;--done-id:#1e3a8a;--done-red:#b91c1c;--done-blue:#1e3a8a;--ev-bg:#F8FAFC;--ev-btn-bg:#FDECEC;--ev-btn-text:#7F1D1D;--sheet:#FFFFFF;--cancel-bg:#F1F5F9;--num-bg:#DBEAFE;--num-text:#2456D6;--verify-bg:#FFFBEB;--verify-text:#0B1220;--verify-sub:#64748B;--shadow:0 8px 28px rgba(15,40,90,.10);color-scheme:light;position:fixed;inset:0;z-index:2147483647;background:linear-gradient(180deg,var(--bg1),var(--bg2));overflow-y:auto;font-family:-apple-system,"Segoe UI",sans-serif;color:var(--text);}'
+ '.cxr.cxr-dark{--bg1:#0A0A0B;--bg2:#0A0A0B;--card:#141416;--text:#F5F5F4;--muted:#A1A1AA;--border:#26262B;--border2:#3F3F46;--input-bg:#16161A;--input-bg2:#16161A;--accent:#FFC400;--gold:#FFC400;--chip-bg:#1A1608;--chip-border:#FFC400;--chip-text:#FFC400;--chip-ok:#4ADE80;--chip-warn:#FFC400;--green-bg:#10251A;--green-text:#4ADE80;--red-bg:#2A1215;--red-text:#F87171;--red-border:#7F1D1D;--blue-bg:#172554;--blue-text:#93C5FD;--paid-bg:#10251A;--err-bg:#2A1215;--pay-bg:#0F1F16;--pay-border:#166534;--amount:#4ADE80;--decl-id:#D4D4D8;--done-id:#93C5FD;--done-red:#F87171;--done-blue:#93C5FD;--ev-bg:#16161A;--ev-btn-bg:#2A1215;--ev-btn-text:#F87171;--sheet:#1C1C1F;--cancel-bg:#26262B;--num-bg:#3A2E00;--num-text:#FFC400;--verify-bg:#1A1608;--verify-text:#F5F5F4;--verify-sub:#A1A1AA;--shadow:0 8px 28px rgba(0,0,0,.45);color-scheme:dark;}'
+ '.cxr-in{max-width:480px;margin:0 auto;padding:18px 14px 26px;}'
+ '.cxr-card{background:var(--card);border:1px solid var(--border);box-shadow:-3px 0 0 #FFC400,var(--shadow);border-radius:12px;padding:18px;margin:0 0 12px 3px;color:var(--text);}'
+ '.cxr-card h3{font-size:14px;font-weight:700;margin:0 0 10px;color:var(--text);}'
+ '.cxr-chead{display:flex;justify-content:space-between;align-items:center;margin:0 0 10px;}'
+ '.cxr-chead h3{margin:0;}'
+ '.cxr-kv{display:flex;justify-content:space-between;align-items:center;padding:7px 0;border-bottom:1px solid var(--border);font-size:13px;}'
+ '.cxr-kv:last-child{border-bottom:none;}'
+ '.cxr-kv .k{color:var(--muted);font-weight:600;white-space:nowrap;}'
+ '.cxr-kv .v{font-weight:700;text-align:right;color:var(--text);}'
+ '.cbadge{font-size:11px;padding:3px 10px;border-radius:999px;font-weight:700;white-space:nowrap;}'
+ '.cb-green{background:var(--green-bg);color:var(--green-text);}'
+ '.cb-red{background:var(--red-bg);color:var(--red-text);}'
+ '.cb-blue{background:var(--blue-bg);color:var(--blue-text);}'
+ '.cxr-grid2{display:grid;grid-template-columns:1fr 1fr;}'
+ '.cxr-grid2>div{padding:0 8px;min-width:0;}'
+ '.cxr-grid2>div:first-child{border-right:1px dashed var(--border);}'
+ '.cxr-srow{padding:7px 2px;border-bottom:1px solid var(--border);}'
+ '.cxr-srow:last-child{border-bottom:none;}'
+ '.cxr-srow .sk{color:var(--muted);font-weight:600;font-size:12px;margin-bottom:5px;white-space:nowrap;}'
+ '.cxr-imei{font-size:13px;margin-bottom:6px;font-weight:700;color:var(--text);white-space:nowrap;}'
+ '.cxr-imei code{font-size:12px;color:var(--text);font-weight:400;white-space:nowrap;}'
+ '.cxr-paid{background:var(--paid-bg);border:2px solid #16A34A;text-align:center;}'
+ '.cxr-paid .t{font-size:18px;font-weight:800;color:var(--green-text);margin-bottom:8px;}'
+ '.cxr-btn{width:100%;padding:16px;font-size:16px;font-weight:800;border:none;border-radius:16px;cursor:pointer;margin-top:8px;}'
+ '.cxr-bp{background:#FFC400;color:#000000;box-shadow:0 8px 20px rgba(255,196,0,.25);}'
+ '.cxr-copy{font-size:12px;padding:6px 12px;border-radius:8px;border:1px solid var(--border2);background:var(--input-bg);cursor:pointer;font-weight:700;color:var(--text);}'
+ '.cxr-load{text-align:center;padding:60px 20px;color:var(--muted);font-size:14px;}'
+ '.cxr-spin{width:36px;height:36px;border:4px solid var(--border);border-top-color:var(--accent);border-radius:50%;margin:0 auto 16px;animation:cxrspin 1s linear infinite;}'
+ '@keyframes cxrspin{to{transform:rotate(360deg);}}'
+ '.cxr-err{background:var(--err-bg);border:1px solid var(--red-border);color:var(--red-text);border-radius:12px;box-shadow:-3px 0 0 #FFC400;padding:14px;font-size:14px;margin-left:3px;}'
+ '.cxr input,.cxr select,.cxr button{font-family:inherit;}'
+ '.cxr input,.cxr select{background:var(--input-bg);color:var(--text);}'
+ '.cxr input::placeholder{color:var(--muted);opacity:1;}'
+ '.cxr button:disabled{opacity:.55;cursor:not-allowed;}'
+ '.cxr button:focus-visible,.cxr input:focus-visible,.cxr select:focus-visible{outline:2px solid var(--accent);outline-offset:2px;}';

function cxrDarkDefault() {
  if (typeof window.__cxr_themeDark === 'boolean') return window.__cxr_themeDark;
  try { var v = localStorage.getItem('__CEIR_THEME_DARK__'); if (v != null) return v === '1'; } catch (e) {}
  return true;
}
window.__cxr_isDark = function () { var r = document.getElementById('cxr-root'); return r ? r.classList.contains('cxr-dark') : cxrDarkDefault(); };
window.__cxr_setTheme = function (dark) {
  window.__cxr_themeDark = !!dark;
  try { localStorage.setItem('__CEIR_THEME_DARK__', dark ? '1' : '0'); } catch (e) {}
  var r = document.getElementById('cxr-root');
  if (r) r.classList.toggle('cxr-dark', !!dark);
};
function ensureOverlay() {
  var root = document.getElementById('cxr-root');
  if (root) { root.classList.toggle('cxr-dark', cxrDarkDefault()); return root; }
  var st = document.createElement('style');
  st.textContent = CSS;
  document.head.appendChild(st);
  root = document.createElement('div');
  root.id = 'cxr-root';
  root.className = 'cxr' + (cxrDarkDefault() ? ' cxr-dark' : '');
  root.innerHTML = '<div class="cxr-in" id="cxr-in"></div>';
  document.body.appendChild(root);
  try {
    new MutationObserver(function () {
      if (!document.getElementById('cxr-root')) { document.body.appendChild(root); console.log('[CEIR] overlay self-heal re-attached'); }
    }).observe(document.body, { childList: true });
  } catch (e) {}
  return root;
}
function setHtml(html) {
  ensureOverlay();
  document.getElementById('cxr-in').innerHTML = html;
}
function showLoading(msg) {
  setHtml('<div class="cxr-card">'
    + '<div style="display:flex;gap:10px">'
    + '<div id="cxr-chip-clear" style="flex:1;background:var(--chip-bg);border:1px solid var(--chip-border);border-radius:14px;padding:11px;text-align:center;font-size:13px;font-weight:800;color:var(--chip-text)">Clearance \u1005\u1010\u1004\u103a\u1014\u1031</div>'
    + '<div id="cxr-chip-ts" style="flex:1;background:var(--chip-bg);border:1px solid var(--chip-border);border-radius:14px;padding:11px;text-align:center;font-size:13px;font-weight:800;color:var(--chip-text)">Turnstile \u1005\u1010\u1004\u103a\u1014\u1031</div></div>'
    + '<div style="margin-top:14px;border:1.5px dashed #F59E0B;background:var(--verify-bg);border-radius:16px;padding:18px;text-align:center">'
    + '<div style="font-weight:700;font-size:15px;color:var(--verify-text)">Verify you are human</div>'
    + '<div style="font-size:11px;color:var(--verify-sub);margin:3px 0 10px">Cloudflare Turnstile \u2014 manual \u101c\u102d\u102f\u101b\u1004\u103a \u1012\u102e\u1019\u103e\u102c\u1015\u1032 \u1014\u103e\u102d\u1015\u103a</div>'
    + '<div id="cxr-ts-slot"></div></div>'
    + '<div class="cxr-load" style="padding:18px"><div class="cxr-spin"></div><div id="cxr-loadmsg">' + esc(msg || 'Checking...') + '</div></div>'
    + '</div>');
  tsSlotStatus('solving', 'verify-device'); // vc53 widget status in loading slot
}
function setLoadMsg(m) {
  var el = document.getElementById('cxr-loadmsg');
  if (el) el.textContent = m;
}
window.__cxr_setLoadMsg = setLoadMsg;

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
window.__cxr_back = function () { window.__cxr_idMode = false; try { Android.goBack(); } catch (e) {} };
window.__cxr_retry = function () { try { Android.retryCheck(); } catch (e) {} };
function deviceCardHtml(info, brand, model) {
  function row(k, v) {
    return '<div class="cxr-kv"><span class="k">' + esc(k) + '</span><span class="v">' + esc(v || '—') + '</span></div>';
  }
  return '<div class="cxr-card"><h3>📱 Device</h3>'
    + row('Manufacturer', info.gsmaManufacturer)
    + row('Brand', brand)
    + '<div class="cxr-kv"><span class="k">Model</span><span class="v" style="color:var(--gold);font-weight:800">' + esc(model || '—') + '</span></div>'
    + row('Allocation date', info.gsmaAllocationDate)
    + row('Operating system', info.gsmaOperatingSystem)
    + row('Device type', info.gsmaDeviceType)
    + '</div>';
}

function statusColHtml(r, idx, showTax) {
  var im = r.IMEI || '';
  var h = '<div><div class="cxr-imei">IMEI ' + ((window.__cxr_slotByImei && window.__cxr_slotByImei[im]) || (idx + 1)) + '<br><code>' + esc(shortImei(im)) + '</code></div>'
    + '<div class="cxr-srow"><div class="sk">IMEI Status</div><div>' + badge('✓ Correct', 'green') + '</div></div>';
  if (showTax) h += '<div class="cxr-srow"><div class="sk">Tax Payment</div><div>' + payBadge(r.paymentState) + '</div></div>';
  h += '<div class="cxr-srow"><div class="sk">Blocking</div><div>' + blockBadge(r.blockState) + '</div></div></div>';
  return h;
}

function statusHeadHtml(list) {
  var a = ((list[0] || {}).IMEI) || '';
  var b = ((list[1] || {}).IMEI) || '';
  return '<div class="cxr-chead"><h3>📊 Status</h3>'
    + (b ? '<button class="cxr-copy" onclick="__cxr_copyBoth(this,\'' + esc(a) + '\',\'' + esc(b) + '\')">📋 Copy both</button>' : '') + '</div>';
}

window.__cxr_copyAll = function (btn) {
  try { Android.copyText((window.__cxr_paidImeis || []).join('\n')); } catch (e) {}
  btn.textContent = '✓ Copied';
  setTimeout(function () { btn.textContent = '📋 Copy all'; }, 1500);
};
function renderPaid(list, opts) {
  opts = opts || {};
  var first = list[0] || {};
  var dev0 = (opts.devices && opts.devices[0]) || {};
  var t = tacLookup(first.IMEI || '');
  var b = dev0.brand || (t && t.brand) || '—';
  var m = dev0.model || (t && t.model) || '—';
  var cols, head;
  if (opts.idCheck) {
    window.__cxr_paidImeis = list.map(function (r) { return r.IMEI || ''; }).filter(Boolean);
    cols = list.map(function (r, i) {
      return '<div><div class="cxr-imei">IMEI ' + (i + 1) + '<br><code>' + esc(shortImei(r.IMEI || '')) + '</code></div>'
        + '<div class="cxr-srow"><div class="sk">Tax Payment</div><div>' + badge('✓ Paid', 'green') + '</div></div></div>';
    }).join('');
    head = '<div class="cxr-chead"><h3>📊 Status</h3>'
      + '<button class="cxr-copy" onclick="__cxr_copyAll(this)">📋 Copy all</button></div>'
      + (opts.declarationId ? '<div class="cxr-kv"><span class="k">Application ID</span><span class="v">' + esc(opts.declarationId)
        + ' <button class="cxr-copy" onclick="__cxr_copyDecl(this)">📋 Copy</button></span></div>' : '');
  } else {
    cols = list.map(function (r, i) { return statusColHtml(r, i, false); }).join('');
    head = statusHeadHtml(list);
  }
  setHtml('<div class="cxr-card cxr-paid"><div class="t">✅ Paid — Done</div>'
    + (opts.idCheck ? '<div style="font-size:17px;font-weight:800;color:var(--green-text)">Success</div><div style="font-size:14px;color:var(--text);margin:4px 0 10px">Your application has been already paid.</div>' : '')
    + '<div style="font-size:15px"><span style="color:var(--muted);font-size:13px;font-weight:600">Brand</span> '
    + '<span style="color:var(--accent);font-weight:800">' + esc(b) + '</span>'
    + '&nbsp;&nbsp;<span style="color:var(--muted);font-size:13px;font-weight:600">Model</span> '
    + '<span style="color:var(--accent);font-weight:800">' + esc(m) + '</span></div></div>'
    + '<div class="cxr-card">' + head + '<div class="cxr-grid2">' + cols + '</div></div>'
   );
}

function renderUnpaid(list, info, brand, model) {
  __cxr_state = { list: list, info: info, brand: brand, model: model, imeis: list.map(function (r) { return r.IMEI || ''; }).filter(Boolean) };
  var cols = list.map(function (r, i) { return statusColHtml(r, i, true); }).join('');
  setHtml(deviceCardHtml(info, brand, model)
    + '<div class="cxr-card">' + statusHeadHtml(list) + '<div class="cxr-grid2">' + cols + '</div>'
    + '<button class="cxr-btn cxr-bp" onclick="__cxr_register(this)">Continue to Register</button></div>'
   );
}

function renderError(msg, diagText, retryFn) {
  var d = ''; // diagnostics stay in Log bar only, never on panel
  setHtml('<div class="cxr-err">⚠️ ' + esc(msg) + '</div>'
    + '<button class="cxr-btn cxr-bp" onclick="' + (retryFn || '__cxr_retry()') + '">↻ ပြန်စမ်း (Retry)</button>'
    + d
   );
}

// ---------------- main check flow ----------------
var checkRunning = false;
window.receiveImeis = function (imei1, imei2) {
  window.__cxr_idMode = false;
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
  var slotByImei = {}; if (imei1) slotByImei[imei1] = 1; if (imei2) slotByImei[imei2] = 2;
  window.__cxr_slotByImei = slotByImei;
  var imeis = parseImeis(imei1, imei2);
  if (!imeis.length) {
    try { var draft = JSON.parse(lsGet('__CEIR_V107_IMEI_DRAFT__') || '[]'); imeis = parseImeis(draft[0], draft[1]); } catch (e) {}
  }
  if (!imeis.length) return Promise.reject(new Error('IMEI မရှိ'));
  lsSet('__CEIR_V107_IMEI_DRAFT__', JSON.stringify(imeis));
  lsDel('__CEIR_V108_PAYSTATE__'); lsDel('__CEIR_V108_RESUME_INTENT__');

  showLoading('Checking IMEI...');
  setChip('cxr-chip-clear', '✓ Clearance', true);
  progress('Checking IMEI...');
  console.log('[CEIR] stage: check-start');

  return clearanceWarmup().then(function () { return ensureTurnstile(); }).then(function (okTs) {
    if (!okTs) throw new Error('Turnstile မပွင့် (network စစ်ပါ)');
    // Fix D: pre-mint the device-data token NOW, in parallel with the Verifies,
    // so the unpaid path doesn't pay another full token round-trip afterwards.
    // If the pre-mint fails, finishUnpaid falls back to a queued mint.
    // Paid-status ground truth: single IMEI/Verify per IMEI (VNI paymentState is unreliable).
    return verifyEachSingle(imeis).then(function (resolved) {
      return { resolved: resolved };
    });
  }).then(function (out) {
    var sorted = sortUnpaidFirst(out.resolved);
    var pc = paidCountOf(sorted);
    console.log('[CEIR] stage: paid-count=' + pc + '/' + sorted.length);
    if (pc === sorted.length) return finishPaid(sorted);
    return finishUnpaid(sorted, sorted.map(function(r){return r.IMEI||'';}).filter(Boolean), null);
  });
}

function finishPaid(list) {
  progress('Paid ✓');
  var first = (list && list[0]) || {};
  return apiJSON('GET', '/openapi/API/Device/personal-device-info?imei=' + encodeURIComponent(first.IMEI || ''), null, null, 1) // vc51 device-data fallback: fail -> renderPaid from verify
    .then(function (r) { return r.json || {}; }, function () { return {}; })
    .then(function (info) {
      var t = tacForResult(first, info);
      var out = buildResultJson(list, info, t.brand, t.model);
      try { Android.onResult(JSON.stringify(out)); } catch (e) {}
      renderPaid(list);
      checkRunning = false;
    });
}

function finishUnpaid(list, imeis) {
  progress('Loading device info...');
  setLoadMsg('Loading device info...');
  console.log('[CEIR] stage: device-info-start');
  return apiJSON('GET', '/openapi/API/Device/personal-device-info?imei=' + encodeURIComponent(imeis[0]), null, null, 1) // vc51 device-data fallback: fail -> renderUnpaid from verify
    .then(function (r) {
      console.log('[CEIR] stage: device-info-done ok=' + r.ok);
      var info = r.json || {};
      var t = tacForResult(list[0], info);
      var brand = t.brand, model = t.model;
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
//    body applicant object -> HTML with hidden EncryptedPayload
//  IRD: in-page form submit posts EncryptedPayload (payment options live on IRD page)
// UNKNOWN: sitekeys for new actions (fallback hooked/default), taxOfficeDivision value,
//  applicant id/requestId source, IRD final user payment page step.
var __cxr_state = null;
function fieldHtml(id, label, type, val) {
  return '<div style="margin-bottom:10px"><div style="font-size:12px;font-weight:700;color:var(--muted);margin-bottom:4px">' + esc(label) + '</div>'
    + '<input id="' + id + '" type="' + (type || 'text') + '" value="' + esc(val || '') + '" style="width:100%;box-sizing:border-box;height:46px;padding:0 12px;border:1px solid var(--border2);border-radius:12px;font-size:15px"></div>';
}
function selectHtml(id, label) {
  return '<div style="margin-bottom:10px"><div style="font-size:12px;font-weight:700;color:var(--muted);margin-bottom:4px">' + esc(label) + '</div>'
    + '<select id="' + id + '" style="width:100%;box-sizing:border-box;padding:12px;border:1px solid var(--border2);border-radius:12px;font-size:15px;background:var(--input-bg);color:var(--text)"><option value="">Loading...</option></select></div>';
}
function fillSelect(id, items, valKey, labelKeys) {
  var el = document.getElementById(id); if (!el) return;
  el.innerHTML = '<option value="">— ရွေးပါ —</option>' + items.map(function (it) {
    var lab = labelKeys.map(function (k) { return it[k]; }).filter(Boolean)[0] || ''; // display name only, codes hidden
    // ext: taxOfficeDivision = static MMR region code from Tax State; office value=officeCode
    var dv = taxDivisionFor(it);
    var div = dv ? ' data-division="' + esc(dv) + '"' : '';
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
  return '<div><div style="font-size:11px;font-weight:700;color:var(--muted);margin-bottom:4px;white-space:nowrap;text-align:center">' + esc(label) + '</div>'
    + '<select id="' + id + '" style="width:100%;height:46px;box-sizing:border-box;padding:0 2px;border:1px solid var(--border2);border-radius:12px;font-size:15px;background:var(--input-bg);color:var(--text);text-align:center;text-align-last:center"></select></div>';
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
    ct.innerHTML = NID_CITIZENSHIP.map(function (c) { return '<option value="' + c.code + '" data-code="' + c.code + '" data-display="' + esc(c.display) + '">' + esc(c.display) + '</option>'; }).join('');
    if (saved.nidCitizenship) { var cv = saved.nidCitizenship; var hit = NID_CITIZENSHIP.filter(function(c){return c.display===cv||c.code===cv;})[0]; ct.value = hit ? hit.code : cv; }
  }
  var day = document.getElementById('f-birthDay');
  if (day) { day.innerHTML = Array.from({length:31},function(_,i){return '<option value="'+(i+1)+'">'+(i+1)+'</option>';}).join(''); if (saved.birthDay) day.value = saved.birthDay; }
  var mon = document.getElementById('f-birthMonth');
  if (mon) { var names=['January','February','March','April','May','June','July','August','September','October','November','December'];
    mon.innerHTML = names.map(function(n,i){return '<option value="'+(i+1)+'">'+n+'</option>';}).join(''); if (saved.birthMonth) mon.value = saved.birthMonth; }
}

// ---- Profile store (ext keys __CEIR_V106_PROFILES__/__CEIR_V106_ACTIVE__, migration from cxr_profiles_v1) ----
var PROFILE_KEY = '__CEIR_V106_PROFILES__';
function newProfileId(){return 'p'+Date.now().toString(36)+Math.random().toString(36).slice(2,8);}
var EXT_FIELD_MAP={nrcState:'nidState',nrcTownship:'nidTownship',nrcCitizenship:'nidCitizenship',nrcRegNo:'nidRegNo',bday:'birthday',taxState:'region'};
function mapProfileData(d,toExt){
  var out={}; d=d||{};
  Object.keys(d).forEach(function(k){out[k]=d[k];});
  Object.keys(EXT_FIELD_MAP).forEach(function(ek){
    var ak=EXT_FIELD_MAP[ek];
    if(toExt){ if(out[ak]!=null&&out[ek]==null)out[ek]=out[ak]; }
    else if(out[ek]!=null&&out[ak]==null)out[ak]=out[ek];
  });
  return out;
}
function loadProfiles() {
  try {
    var raw=lsGet(PROFILE_KEY);
    if(raw){var j=JSON.parse(raw);
      var list=Array.isArray(j)?j:(j.profiles||j.list||[]);
      if(list.length){list=list.map(function(pr){return{id:pr.id||newProfileId(),name:pr.name||'Default',data:mapProfileData(pr.data||{},false)};});
        var aid=lsGet('__CEIR_V106_ACTIVE__')||lsGet('__CEIR_V106_PROFILES__ACTIVE__')||j.activeId;
        var idx=0;list.forEach(function(pr,i){if(pr.id===aid)idx=i;});
        return{list:list,active:idx};}}
    var old=JSON.parse(lsGet('cxr_profiles_v1')||'null');
    if(old&&old.list&&old.list.length){
      var migrated={list:old.list.map(function(pr){return{id:pr.id||newProfileId(),name:pr.name||'Default',data:mapProfileData(pr.data||{},false)};}),active:old.active||0};
      saveProfiles(migrated);return migrated;}
  } catch (e) { console.log('[CEIR] profile load error: '+((e&&e.message)||e)); }
  return { list: [{ id:newProfileId(), name: 'Default', data: {} }], active: 0 };
}
function saveProfiles(p) {
  try { lsSet(PROFILE_KEY, JSON.stringify(p.list.map(function(pr){return{id:pr.id,name:pr.name,data:pr.data||{}};})));
    var aid=(p.list[p.active]||p.list[0]||{}).id||'';
    lsSet('__CEIR_V106_ACTIVE__',aid); lsSet('__CEIR_V106_PROFILES__ACTIVE__',aid); } catch (e) {}
}
var __profiles = loadProfiles();
function activeProfile() { return __profiles.list[__profiles.active] || __profiles.list[0]; }
function profileRowHtml() {
  var opts = __profiles.list.map(function (pr, i) {
    return '<option value="' + i + '"' + (i === __profiles.active ? ' selected' : '') + '>' + esc(pr.name) + '</option>';
  }).join('');
  function btn(label, fn) { return '<button style="flex:0 0 auto;padding:6px 9px;border:1.5px solid var(--border2);border-radius:8px;font-size:14px;background:var(--input-bg);color:var(--text);text-align:center" onclick="' + fn + '">' + label + '</button>'; }
  return '<div style="display:flex;gap:6px;align-items:center;margin-bottom:10px">'
    + '<select id="cxr-profile-sel" onchange="__cxr_profileSelect(this.value)" style="flex:1;min-width:0;padding:9px 8px;border:1.5px solid var(--border);border-radius:10px;font-size:14px;background:var(--input-bg2);color:var(--text)">' + opts + '</select>'
    + btn('+', '__cxr_profileAdd()') + btn('✎', '__cxr_profileRename()') + btn('🗑', '__cxr_profileDel()')
    + btn('📤', '__cxr_profileExport()') + btn('📥', '__cxr_profileImport()')
    + '<input id="cxr-profile-file" type="file" accept="application/json,.json" style="display:none" onchange="__cxr_profileImportFile(this)">'
    + '</div>';
}
function __cxr_profileDialog(title, initial, okLabel, onOk) {
  var old = document.getElementById('cxr-profile-dialog'); if (old) old.remove();
  var wrap = document.createElement('div'); wrap.id = 'cxr-profile-dialog';
  wrap.setAttribute('style', 'position:fixed;inset:0;background:rgba(0,0,0,.45);z-index:99999;display:flex;align-items:center;justify-content:center;padding:18px;box-sizing:border-box');
  var sheet = document.createElement('div');
  sheet.setAttribute('style', 'background:var(--input-bg);border-radius:24px;padding:22px;width:100%;max-width:420px;box-sizing:border-box;box-shadow:0 8px 30px rgba(0,0,0,.25)');
  var h = document.createElement('div'); h.textContent = title;
  h.setAttribute('style', 'font-size:16px;font-weight:600;color:var(--text);margin-bottom:14px');
  sheet.appendChild(h);
  var input = null;
  if (initial != null) {
    input = document.createElement('input'); input.type = 'text'; input.value = initial;
    input.setAttribute('style', 'width:100%;box-sizing:border-box;border:1.5px solid var(--border2);border-radius:12px;padding:11px 12px;font-size:15px;color:var(--text)');
    sheet.appendChild(input);
  }
  var row = document.createElement('div');
  row.setAttribute('style', 'display:flex;justify-content:flex-end;gap:10px;margin-top:18px');
  var cancel = document.createElement('button'); cancel.textContent = 'Cancel';
  cancel.setAttribute('style', 'background:var(--cancel-bg);color:var(--text);border:0;border-radius:999px;padding:9px 18px;font-size:14px');
  cancel.onclick = function () { wrap.remove(); };
  var ok = document.createElement('button'); ok.textContent = okLabel || 'OK';
  ok.setAttribute('style', 'background:#2563eb;color:#fff;border:0;border-radius:999px;padding:9px 22px;font-size:14px;font-weight:600');
  ok.onclick = function () { var v = input ? input.value : true; wrap.remove(); onOk(v); };
  row.appendChild(cancel); row.appendChild(ok); sheet.appendChild(row);
  wrap.appendChild(sheet); ensureOverlay().appendChild(wrap);
  if (input) { input.focus(); input.select(); }
}
window.__cxr_profileSelect = function (v) { __profiles.active = parseInt(v, 10) || 0; saveProfiles(__profiles); mark('t_profile_select', {}); window.__cxr_register(); };
window.__cxr_profileAdd = function () { __cxr_profileDialog('Profile name','Default','OK',function(n){ n=String(n).trim(); if(!n){console.log('[CEIR] profile add rejected: blank name');return;} __profiles.list.push({ id:newProfileId(), name: n, data: {} }); __profiles.active = __profiles.list.length - 1; saveProfiles(__profiles); window.__cxr_register(); }); };
window.__cxr_profileRename = function () { var pr = activeProfile(); __cxr_profileDialog('Profile name', pr.name,'OK',function(n){ n=String(n).trim(); if(!n){console.log('[CEIR] profile rename rejected: blank name');return;} pr.name = n; saveProfiles(__profiles); window.__cxr_register(); }); };
window.__cxr_profileDel = function () { if (__profiles.list.length <= 1) { console.log('[CEIR] profile delete-last rejected'); return; } __cxr_profileDialog('Delete profile "' + activeProfile().name + '"?', null,'OK',function(){ __profiles.list.splice(__profiles.active, 1); __profiles.active = 0; saveProfiles(__profiles); window.__cxr_register(); }); };
window.__cxr_profileExport = function () {
  var out={v:'106l',exportedAt:new Date().toISOString(),
    profiles:__profiles.list.map(function(pr){return{id:pr.id,name:pr.name,data:mapProfileData(pr.data||{},true)};}),
    activeId:(activeProfile()||{}).id||''};
  var text = JSON.stringify(out, null, 2);
  var d=new Date();var fname='ceir-profiles-'+d.getFullYear()+('0'+(d.getMonth()+1)).slice(-2)+('0'+d.getDate()).slice(-2)+'.json';
  try { Android.saveTextFile(fname, text); } catch (e) {
    var blob = new Blob([text], { type: 'application/json' });
    var a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = fname; a.click();
  }
  mark('t_profile_export', {});
};
window.__cxr_profileImport = function () { var f = document.getElementById('cxr-profile-file'); if (f) f.click(); };
window.__cxr_profileImportFile = function (input) {
  var file = input.files && input.files[0]; input.value='';
  if (!file) return;
  file.text().then(function (t) {
    var j = JSON.parse(t);
    var incoming=Array.isArray(j)?j:(j.profiles||j.list||[]);
    if(!incoming.length)throw new Error('no profiles in file');
    var added=0,updated=0;
    incoming.forEach(function(pr){
      var id=pr.id||newProfileId();var data=mapProfileData(pr.data||{},false);
      var hit=null;__profiles.list.forEach(function(x){if(x.id===id)hit=x;});
      if(hit){hit.name=pr.name||hit.name;hit.data=data;updated++;}
      else{__profiles.list.push({id:id,name:pr.name||'Default',data:data});added++;}
    });
    if(j.activeId)__profiles.list.forEach(function(pr,i){if(pr.id===j.activeId)__profiles.active=i;});
    saveProfiles(__profiles);
    console.log('[CEIR] profile import added='+added+' updated='+updated);
    mark('t_profile_import', {}); window.__cxr_register();
  }).catch(function (e) { console.log('[CEIR] profile import error: '+((e&&e.message)||e)); });
};
var PROFILE_FIELDS = ['fullName','nationalId','nidState','nidTownship','nidCitizenship','nidRegNo','birthDay','birthMonth','birthYear','birthday','phone','email','address','taxpayerType','region','taxOffice','taxOfficeDivision','township','docType'];
function collectProfile() {
  var d = {};
  var cur=(activeProfile()||{}).data||{};
  Object.keys(cur).forEach(function(k){d[k]=cur[k];});
  PROFILE_FIELDS.forEach(function (k) { var el=document.getElementById('f-'+k); if(el)d[k]=String(el.value||''); });
  var reg=document.getElementById('f-region');
  if(reg&&reg.selectedIndex>=0&&reg.options[reg.selectedIndex])d.taxOfficeDivision=reg.options[reg.selectedIndex].dataset.division||d.taxOfficeDivision||'';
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

// ---- Evidence image auto compress (ext base + 470-500KB band refine) ----
var __evidence = {}; // key -> {blob, name}
var __compressCoreSrc = `
async function compressCore(file) {
  var MAXB = 500 * 1024, MINB = 470 * 1024, TARGETB = 485 * 1024;
  var bmp = await createImageBitmap(file);
  var origW = bmp.width, origH = bmp.height;
  var scale0 = Math.min(1, 1600 / Math.max(origW, origH));
  var w = Math.max(1, Math.round(origW * scale0)), h = Math.max(1, Math.round(origH * scale0));
  var encodes = 0, best = null, last = null;
  async function encode(q) {
    encodes++;
    var blob;
    if (typeof OffscreenCanvas !== 'undefined') {
      var oc = new OffscreenCanvas(w, h);
      oc.getContext('2d').drawImage(bmp, 0, 0, w, h);
      blob = await oc.convertToBlob({ type: 'image/jpeg', quality: q });
    } else {
      var canvas = document.createElement('canvas');
      canvas.width = w; canvas.height = h;
      canvas.getContext('2d').drawImage(bmp, 0, 0, w, h);
      blob = await new Promise(function (res, rej) {
        canvas.toBlob(function (b) { b ? res(b) : rej(new Error('canvas.toBlob null')); }, 'image/jpeg', q);
      });
    }
    last = blob;
    if (blob.size <= MAXB && (!best || Math.abs(blob.size - TARGETB) < Math.abs(best.size - TARGETB))) best = blob;
    return blob;
  }
  // ext base: quality 0.85 step -0.1 toward 480KB, dimension x0.8 when needed;
  // band refine: binary search quality (max 4 refine encodes), total encodes <= 8.
  var q = 0.85, lo = null, hi = null, refine = 0;
  var blob = await encode(q);
  while (encodes < 8 && !(blob.size >= MINB && blob.size <= MAXB)) {
    if (blob.size > MAXB) {
      hi = q;
      if (lo !== null && refine < 4) { refine++; q = (lo + hi) / 2; }
      else if (q > 0.65) q = Math.round((q - 0.1) * 100) / 100;
      else if (w > 400) { w = Math.max(400, Math.round(w * 0.8)); h = Math.max(1, Math.round(h * 0.8)); q = 0.7; lo = null; hi = null; }
      else if (q > 0.3) q = Math.max(0.3, Math.round((q - 0.1) * 100) / 100);
      else break;
    } else {
      lo = q;
      if (hi !== null && refine < 4) { refine++; q = (lo + hi) / 2; }
      else if (q < 0.95 && refine < 4) { refine++; q = Math.min(0.95, q + (0.95 - q) / 2); }
      else {
        var capW = Math.min(origW, 1600), capH = Math.round(capW * origH / origW);
        if (w >= capW) break;
        var up = Math.min(capW / w, Math.sqrt(TARGETB / Math.max(1, blob.size)));
        if (up <= 1.01) break;
        w = Math.round(w * up); h = Math.round(h * up); lo = null; hi = null;
      }
    }
    blob = await encode(q);
  }
  try { bmp.close(); } catch (e) {}
  return best || last;
}`;
function compressImage(file, onProgress) {
  if (file.size <= 500 * 1024) return Promise.resolve({ blob: file, name: file.name, compressed: false });
  if (onProgress) onProgress(20);
  var work = new Promise(function (resolve, reject) {
    var done = false;
    function mainFallback() {
      if (done) return;
      try {
        var fn = new Function(__compressCoreSrc + '; return compressCore;')();
        fn(file).then(function (b) { if (!done) { done = true; resolve(b); } },
                      function (e) { if (!done) { done = true; reject(e); } });
      } catch (e) { if (!done) { done = true; reject(e); } }
    }
    try {
      var src = __compressCoreSrc + '\nonmessage=function(e){compressCore(e.data).then(function(b){postMessage(b);},function(err){postMessage({error:String(err&&err.message||err)});});};';
      var worker = new Worker(URL.createObjectURL(new Blob([src], { type: 'text/javascript' })));
      worker.onmessage = function (e) {
        try { worker.terminate(); } catch (err) {}
        if (e.data && e.data.error) { console.log('[CEIR] evidence worker fail, main fallback'); mainFallback(); }
        else if (!done) { done = true; resolve(e.data); }
      };
      worker.onerror = function () { try { worker.terminate(); } catch (err) {} console.log('[CEIR] evidence worker error, main fallback'); mainFallback(); };
      worker.postMessage(file);
    } catch (e) { mainFallback(); }
  }).then(function (blob) {
    if (onProgress) onProgress(100);
    return { blob: blob, name: (file.name || 'evidence').replace(/\.[^.]+$/, '') + '.jpg', compressed: true };
  });
  var __compressTimer = null;
  var __compressTimeout = new Promise(function (resolve) {
    __compressTimer = setTimeout(function () { console.log('[CEIR] evidence compress timeout 25s, fallback original'); resolve({ blob: file, name: file.name, compressed: false }); }, 25000);
  });
  return Promise.race([work, __compressTimeout]).then(function (v) { clearTimeout(__compressTimer); return v; },
    function (e) { clearTimeout(__compressTimer); throw e; });
}
function saveEvidenceToPhone(key, out) {
  if (!out || !out.compressed) return;
  try {
    var name = 'ceir-evidence-' + key + '-' + Date.now() + '.jpg';
    out.blob.arrayBuffer().then(function (buf) {
      var bytes = new Uint8Array(buf), bin = '', CH = 32768;
      for (var i = 0; i < bytes.length; i += CH) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + CH));
      Android.saveEvidenceImage(name, btoa(bin));
      console.log('[CEIR] evidence-save ' + name + ' ' + Math.round(out.blob.size / 1024) + 'KB');
    }).catch(function () { console.log('[CEIR] evidence-save fail ' + name); });
  } catch (e) { console.log('[CEIR] evidence-save fail'); }
}
function evidenceCount(){return ['imeiScreenshot','nrcFront','nrcBack'].filter(function(k){return !!__evidence[k];}).length;}
function updateEvidenceConfirm(){
  var b=document.getElementById('cxr-confirm-btn');
  if(b&&__cxr_state&&__cxr_state.evidencePhase)b.disabled=evidenceCount()<3;
  if(evidenceCount()>=3) presolveEvidenceToken();
}
// update-evidence token pre-solve: mint as soon as 3 evidence images are
// ready (evidence phase only, so it never fights the register token).
// Widget renders in the visible cxr-ts-slot; if a checkbox is needed the
// before-interactive callback scrolls it into view. 5min expiry: an old
// pre-solved token is discarded and a fresh one minted at upload time.
var __evTokenPre = null; // {promise, startedAt, solvedAt}
function presolveEvidenceToken(){
  try{
    if(!__cxr_state||!__cxr_state.evidencePhase) return;
    if(__evTokenPre && Date.now()-__evTokenPre.startedAt<300000) return;
    var slot=document.getElementById('cxr-ts-slot'); if(slot) slot.style.display='';
    var rec={startedAt:Date.now(),solvedAt:0,promise:null};
    rec.promise=freshTokenQueued('update-evidence').then(function(t){rec.solvedAt=Date.now();console.log('[CEIR] evidence token pre-solved');return t;},
      function(e){console.log('[CEIR] evidence token pre-solve fail, fresh at upload');if(__evTokenPre===rec)__evTokenPre=null;return null;});
    __evTokenPre=rec;
  }catch(e){}
}
function takeEvidenceToken(){
  var rec=__evTokenPre; __evTokenPre=null;
  if(!rec) return freshTokenQueued('update-evidence');
  if(Date.now()-rec.startedAt>=300000){console.log('[CEIR] evidence token pre-solve expired 5min, discard + fresh');return freshTokenQueued('update-evidence');}
  return rec.promise.then(function(t){
    if(t && rec.solvedAt && Date.now()-rec.solvedAt<300000) return t;
    if(t) console.log('[CEIR] evidence token pre-solve expired 5min, discard + fresh');
    return freshTokenQueued('update-evidence');
  });
}
window.__cxr_evidencePick = function (key, input) {
  var file = input.files && input.files[0]; if (!file) return;
  var st = document.getElementById('ev-st-' + key);
  if (st) st.textContent = '⏳ compressing ' + Math.round(file.size / 1024) + 'KB…';
  mark('t_evidence_compress_start', { key: key, kb: Math.round(file.size / 1024) });
  compressImage(file, function (pct) { if (st) st.textContent = '⏳ compressing ' + Math.round(file.size / 1024) + 'KB… ' + pct + '%'; }).then(function (out) {
    __evidence[key] = out;
    saveEvidenceToPhone(key, out);
    updateEvidenceConfirm();
    if (st) st.textContent = '✅ ' + out.name + ' (' + Math.round(file.size / 1024) + 'KB → ' + Math.round(out.blob.size / 1024) + 'KB)';
    mark('t_evidence_compress_ok', { key: key, kb: Math.round(out.blob.size / 1024), compressed: !!out.compressed });
  }).catch(function (e) {
    __evidence[key] = { blob: file, name: file.name, compressed: false };
    updateEvidenceConfirm();
    if (st) st.textContent = '⚠️ compress မရ — original ' + Math.round(file.size / 1024) + 'KB → ' + Math.round(file.size / 1024) + 'KB';
    mark('t_evidence_compress_err', { key: key });
  });
};
function evidenceFieldHtml(key, label) {
  return '<div style="border:1px solid var(--border2);border-radius:12px;box-shadow:-3px 0 0 #FFC400;padding:12px;margin:0 0 10px 3px;background:var(--ev-bg)">'
    + '<div style="font-weight:700;font-size:14px;margin-bottom:8px">' + esc(label) + '</div>'
    + '<input type="file" accept="image/*" onchange="__cxr_evidencePick(\'' + key + '\',this)" style="font-size:13px">'
    + '<div id="ev-st-' + key + '" style="font-size:12px;color:var(--muted);margin-top:6px">No file chosen</div></div>';
}
function uploadEvidences(hash) {
  var ORDER = ['imeiScreenshot', 'nrcFront', 'nrcBack'];
  var keys = ORDER.filter(function (k) { return !!__evidence[k]; });
  if (!keys.length || !hash) return Promise.resolve({ uploaded: 0 });
  var CANDIDATES = ['files', 'file', 'evidence', 'attachments', 'upload'];
  var remembered = lsGet('__CEIR_V106_EVIDENCE_FIELD__') || lsGet('cxr_evidence_field');
  if (remembered && CANDIDATES.indexOf(remembered) > 0) { CANDIDATES.splice(CANDIDATES.indexOf(remembered), 1); CANDIDATES.unshift(remembered); }
  function attempt(i, tries, challengeRetried) {
    if (i >= CANDIDATES.length) return Promise.resolve({ uploaded: 0 });
    tries = tries || 0;
    return ((i === 0 && !tries && !challengeRetried) ? takeEvidenceToken() : freshTokenQueued('update-evidence')).then(function (token) {
      var fd = new FormData();
      keys.forEach(function (k) { fd.append(CANDIDATES[i], __evidence[k].blob, __evidence[k].name); });
      mark('t_evidence_upload_start', { count: keys.length, field: CANDIDATES[i] });
      var url = API_BASE + '/openapi/API/declaration-file?declarationHash=' + encodeURIComponent(hash)
        + '&fileTypes=IMEI&fileTypes=PROFILE&fileTypes=PROFILE&altchaData=' + encodeURIComponent(token);
      return fetch(url, { method: 'POST', credentials: 'include', body: fd }).then(function (r) {
        return r.text().then(function (text) {
          mark(r.ok ? 't_evidence_upload_ok' : 't_evidence_upload_err', { status: r.status, count: keys.length, field: CANDIDATES[i] });
          if (r.ok) { lsSet('__CEIR_V106_EVIDENCE_FIELD__', CANDIDATES[i]); return { uploaded: keys.length, status: r.status, field: CANDIDATES[i] }; }
          if ((isChallengeHtml(text) || r.status === 403) && !challengeRetried) { console.log('[CEIR] evidence upload challenge/403, fresh-token retry once status=' + r.status); return sleep(backoffMs(1)).then(function () { return attempt(i, tries, true); }); }
          if (/captcha failed/i.test(text) && tries < 1) { try { healWidgetSlot('update-evidence', 0); } catch (e) {} return attempt(i, tries + 1, challengeRetried); }
          if ((r.status === 400 || r.status === 415 || /field/i.test(text)) && tries < 1) return attempt(i, tries + 1, challengeRetried);
          if (r.status === 400 || r.status === 415 || /field/i.test(text)) return attempt(i + 1, 0, challengeRetried);
          if (tries < 1) return attempt(i, tries + 1, challengeRetried);
          return attempt(i + 1, 0, challengeRetried);
        });
      }, function () { return tries < 1 ? attempt(i, tries + 1, challengeRetried) : attempt(i + 1, 0, challengeRetried); });
    });
  }
  return attempt(0, 0, false);
}

window.__cxr_register = function (btn) {
  if (!__cxr_state || __busy.registerOpen) return;
  __busy.registerOpen = true; setTimeout(function(){ __busy.registerOpen = false; }, 800);
  mark('t_register_open', {});
  var list = __cxr_state.list || [];
  var cols = list.map(function (r, i) { return statusColHtml(r, i, true); }).join('');
  var pc = paidCountOf(list);
  var mixed = pc > 0 && pc < list.length; // paid count: 0=unpaid, all=paid, else mixed
  __cxr_state.mixed = mixed; __cxr_state.evidencePhase = false;
  setHtml(profileRowHtml()
    + deviceCardHtml(__cxr_state.info || {}, (__cxr_state.brand || ''), (__cxr_state.model || ''))
    + '<div class="cxr-card">' + statusHeadHtml(list) + '<div class="cxr-grid2">' + cols + '</div></div>'
    // Register card: Cloudflare Turnstile widget stays VISIBLE at card top, never hidden/closed.
    + '<div class="cxr-card"><h3>📝 Register</h3>'
    + '<div id="cxr-ts-slot"></div></div>'
    + '<div class="cxr-card"><h3><span style="background:var(--num-bg);color:var(--num-text);border-radius:50%;padding:2px 9px">4</span> National ID</h3>'
    + '<div style="display:flex;gap:6px;align-items:flex-end"><div style="flex:0 0 58px">' + nidSelectHtml('f-nidState', 'State/Div.') + '</div>'
    + '<div style="flex:0 0 84px">' + nidSelectHtml('f-nidTownship', 'Township') + '</div>'
    + '<div style="flex:0 0 68px">' + nidSelectHtml('f-nidCitizenship', 'Citizenship') + '</div>'
    + '<div style="flex:1;min-width:104px;padding-right:10px;box-sizing:border-box"><div style="font-size:11px;font-weight:700;color:var(--muted);margin-bottom:4px;white-space:nowrap;text-align:center">Register No</div>'
    + '<input id="f-nidRegNo" type="text" inputmode="numeric" style="width:100%;box-sizing:border-box;height:46px;padding:0 8px;border:1px solid var(--border2);border-radius:12px;font-size:15px;text-align:center"></div></div>'
    + '<input id="f-nationalId" type="hidden"></div>'
    + '<div class="cxr-card"><h3><span style="background:var(--num-bg);color:var(--num-text);border-radius:50%;padding:2px 9px">5</span> Personal Info</h3>'
    + fieldHtml('f-fullName', 'Full Name *')
    + '<div style="font-size:12px;font-weight:700;color:var(--muted);margin-bottom:4px">Birthday</div>'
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
      ? '<button id="cxr-evidences-btn" class="cxr-btn" style="background:var(--ev-btn-bg);border:2px solid #B3261E;color:var(--ev-btn-text)" onclick="__cxr_submitRegister(this)">Evidences</button>'
        + '<div class="cxr-card" id="cxr-evidence-card" style="display:none"><h3><span style="background:var(--num-bg);color:var(--num-text);border-radius:50%;padding:2px 9px">6</span> Upload Evidences</h3>'
        + evidenceFieldHtml('imeiScreenshot', '*#06# screenshot')
        + evidenceFieldHtml('nrcFront', 'NRC - Front')
        + evidenceFieldHtml('nrcBack', 'NRC - Back')
        + '<div style="font-size:12px;color:var(--muted)">Each file max 500KB (auto compress)</div>'
        + '<div id="ev-err"></div>'
        + '<button id="cxr-confirm-btn" class="cxr-btn" style="background:#16A34A;color:#fff" disabled onclick="__cxr_confirmUpload(this)">Confirm &amp; Submit</button></div>'
      : '<button id="cxr-confirm-btn" class="cxr-btn cxr-bp" onclick="__cxr_submitRegister(this)">Register &amp; Calculate</button>')
   );
  initNidSelects((activeProfile() || {}).data || {});
  applyProfile();
  // save profile on any form input (values never logged)
  var root = document.getElementById('cxr-in');
  if (root) root.addEventListener('input', function () { persistProfile(); });
  var saved = (activeProfile() || {}).data || {};
  function fillStaticRegions() {
    fillSelect('f-region', TAX_STATES.map(function(t){return{code:t.code,nameEn:t.name,nameMm:t.mm};}), 'code', ['nameMm', 'nameEn', 'code']);
  }
  apiJSON('GET', '/openapi/API/backoffice/tax-region', null).then(function (r) {
    var items = listOf(r.json);
    if (!items.length) { console.log('[CEIR] tax-region empty, static list'); fillStaticRegions(); }
    else fillSelect('f-region', items, 'code', ['nameMm', 'nameEn', 'code']);
    if (saved.region) { setVal('f-region', saved.region); if (formVal('f-region')) loadRegionLists(saved.region, saved); }
  }).catch(function (e) { console.log('[CEIR] tax-region load fail: ' + ((e&&e.message)||e)); fillStaticRegions();
    if (saved.region) { setVal('f-region', saved.region); if (formVal('f-region')) loadRegionLists(saved.region, saved); } });
  var reg = document.getElementById('f-region');
  reg.onchange = function () {
    var off = document.getElementById('f-taxOffice');
    if (!reg.value) { if (off) off.innerHTML = '<option value="">— ရွေးပါ —</option>'; }
    else loadRegionLists(reg.value, {});
    persistProfile();
  };
  function loadRegionLists(code, restore) {
    var off = document.getElementById('f-taxOffice');
    var cacheKey = '__CEIR_TAX_OFFICE_CACHE__' + code;
    try { var c = JSON.parse(lsGet(cacheKey) || 'null');
      if (c && c.items && Date.now() - (c.savedAt || 0) < 7 * 24 * 3600 * 1000) {
        fillSelect('f-taxOffice', c.items, 'officeCode', ['officeNameMm', 'officeNameEn', 'officeCode']);
        if (restore.taxOffice) setVal('f-taxOffice', restore.taxOffice); return; } } catch (e) {}
    if (off) off.innerHTML = '<option value="">Loading...</option>';
    apiJSON('GET', '/openapi/API/backoffice/tax-office?regionCode=' + encodeURIComponent(code), null).then(function (r) {
      var items = listOf(r.json);
      lsSet(cacheKey, JSON.stringify({ savedAt: Date.now(), items: items }));
      fillSelect('f-taxOffice', items, 'officeCode', ['officeNameMm', 'officeNameEn', 'officeCode']);
      if (restore.taxOffice) setVal('f-taxOffice', restore.taxOffice);
    }).catch(function (e) { console.log('[CEIR] tax-office load fail: ' + ((e&&e.message)||e)); if (off) off.innerHTML = '<option value="">-</option>'; });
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
window.__cxr_submitRegister = function (btn) {
  if (__busy.register) return;
  // mixed: Evidences button registers; Confirm inside card uploads (ext flow)
  if (__cxr_state && __cxr_state.mixed && __cxr_state.evidencePhase) return;
  var nid = '';
  if (formVal('f-nidState') && formVal('f-nidRegNo')) {
    var cit = formVal('f-nidCitizenship') || 'N';
    var citHit = NID_CITIZENSHIP.filter(function(c){return c.display===cit||c.code===cit;})[0];
    nid = toEngDigits(formVal('f-nidState')) + '/' + formVal('f-nidTownship') + '(' + (citHit ? citHit.code : cit) + ')' + toEngDigits(formVal('f-nidRegNo'));
    setVal('f-nationalId', nid);
  }
  var bday = '2002-01-01';
  if (formVal('f-birthYear') && formVal('f-birthMonth') && formVal('f-birthDay')) {
    bday = toEngDigits(formVal('f-birthYear')) + '-' + ('0' + toEngDigits(formVal('f-birthMonth'))).slice(-2) + '-' + ('0' + toEngDigits(formVal('f-birthDay'))).slice(-2);
  }
  setVal('f-birthday', bday);
  var regEl = document.getElementById('f-region');
  var division = '';
  if (regEl && regEl.selectedIndex >= 0 && regEl.options[regEl.selectedIndex])
    division = regEl.options[regEl.selectedIndex].dataset.division || '';
  if (!division) division = taxDivisionFor({ code: formVal('f-region') });
  persistProfile();
  // ext applicant order exact
  var applicant = {
    id: null, requestId: null,
    taxpayerType: 'Individual', isForeigner: false, tin: null,
    nationalId: nid, fullName: formVal('f-fullName'), birthday: bday,
    address: formVal('f-address'), email: formVal('f-email'), phone: formVal('f-phone'),
    regionCode: null, townshipCode: null, uin: null,
    taxOfficeDivision: division || null, taxOfficeCode: formVal('f-taxOffice')
  };
  if (!applicant.fullName || !applicant.phone || !applicant.taxOfficeCode) {
    inlineError('f-err', 'Full Name / Phone / Tax Office ဖြည့်ပါ', null);
    return;
  }
  __cxr_state.applicant = applicant;
  if (!__cxr_state.mixed) __evidence = {};
  __busy.register = true;
  var restore = busyBtn(btn || document.getElementById(__cxr_state.mixed ? 'cxr-evidences-btn' : 'cxr-confirm-btn'), 'Registering...');
  mark('t_register_submit', {});
  var errEl = document.getElementById('f-err'); if (errEl) errEl.innerHTML = '';
  function doRegister() {
    var body = { imeisList: [{ imeis: __cxr_state.imeis }], applicant: applicant };
    return apiJSON('POST', '/openapi/API/IMEI/RegistrationRequest?source=' + (__cxr_state.mixed ? 'ADDITIONAL_INDIVIDUAL' : 'LEGAL_INDIVIDUAL'), body);
  }
  var pre = Promise.resolve();
  if (__cxr_state.mixed) {
    var unpaid = (__cxr_state.list || []).filter(function(r){return !isPaidResult(r);})[0];
    var uimei = (unpaid && unpaid.IMEI) || __cxr_state.imeis[0];
    pre = apiJSON('GET', '/openapi/API/IMEI/imei-unpaid-request?imei=' + encodeURIComponent(uimei), null)
      .then(function(r){ if(!r.ok) console.log('[CEIR] check-unpaid warn status='+r.status+', continue'); },
            function(e){ console.log('[CEIR] check-unpaid warn: '+((e&&e.message)||e)+', continue'); });
  }
  pre.then(doRegister).then(function (r) {
    var j = r.json || {};
    try { console.log('[CEIR] register-response status=' + r.status + ' body=' + maskPersonal(String(r.text || '').slice(0, 600))); } catch (e) {}
    var reg = j.Registry || j.registry || {};
    var reason = j.Reason || j.reason || reg.Reason || '';
    var did = reg.DeclarationID || reg.declarationId || j.DeclarationID || '';
    if (!(reason === 'SUCCESSFUL_REGISTRATION' || did)) throw new Error(j.ErrorMessage || j.errorMessage || ('Register API ' + r.status));
    __cxr_state.declarationId = did;
    // vc39 — ID appeared: save to History at once (local bridge, no token).
    try { if (did && window.Android && Android.saveDeclarationId) Android.saveDeclarationId(did, (__cxr_state.imeis || []).join(',')); } catch (e) {}
    __cxr_state.declarationHash = reg.DeclarationHash || reg.declarationHash || j.DeclarationHash || '';
    __cxr_state.amount = reg.amount != null ? reg.amount : '';
    __cxr_state.currency = reg.Currency || reg.currency || 'MMK';
    __cxr_state.collectingSum = collectingFromReg(reg, j);
    __cxr_state.basePriceSum = reg.basePriceSum != null ? reg.basePriceSum : (j.basePriceSum != null ? j.basePriceSum : null);
    mark('t_register_ok', { has_hash: !!__cxr_state.declarationHash });
    if (__cxr_state.mixed) {
      if (!__cxr_state.declarationHash) throw new Error('DeclarationHash မရှိ — mixed ဆက်မရဘူး');
      __cxr_state.evidencePhase = true;
      restore(); __busy.register = false;
      var eb = document.getElementById('cxr-evidences-btn');
      if (eb) eb.style.display = 'none';
      var b = document.getElementById('cxr-confirm-btn');
      if (b) b.disabled = evidenceCount() < 3;
      window.__cxr_showEvidences();
      return null;
    }
    // unpaid: applicant fetch right after register, patch id/requestId only, rest local
    return apiJSON('GET', '/openapi/API/request/applicant?declarationHash=' + encodeURIComponent(__cxr_state.declarationHash), null)
      .then(function (ar) {
        var a = (ar.json && (ar.json.applicant || ar.json)) || {};
        if (a.id != null) applicant.id = a.id;
        if (a.requestId != null) applicant.requestId = a.requestId;
      }, function () {})
      .then(function () { restore(); __busy.register = false; renderDeclaration(reg); });
  }).catch(function (e) {
    restore(); __busy.register = false;
    mark('t_register_err', {});
    if (!inlineError('f-err', 'Register မရဘူး: ' + ((e && e.message) || e), '__cxr_submitRegister()'))
      renderError('Register မရဘူး: ' + ((e && e.message) || e), null, '__cxr_submitRegister()');
  });
};
window.__cxr_confirmUpload = function (btn) {
  if (__busy.upload) return;
  if (evidenceCount() < 3) { inlineError('ev-err', 'Evidences 3 files အကုန် လိုတယ်', null); return; }
  __busy.upload = true;
  var restore = busyBtn(btn || document.getElementById('cxr-confirm-btn'), 'Uploading...');
  uploadEvidences(__cxr_state.declarationHash).then(function (res) {
    if (!res || !res.uploaded) throw new Error('Evidences upload မရဘူး');
  }).then(function () {
    restore(); __busy.upload = false;
    renderDone();
  }).catch(function (e) {
    restore(); __busy.upload = false;
    if (!inlineError('ev-err', 'Upload မရဘူး: ' + ((e && e.message) || e), '__cxr_confirmUpload()'))
      renderError('Upload မရဘူး: ' + ((e && e.message) || e), null, '__cxr_confirmUpload()');
  });
};
function renderDone() {
  var did = __cxr_state.declarationId || '';
  setHtml('<div class="cxr-card">'
    + '<div style="font-size:18px;font-weight:700;color:var(--done-blue);margin-bottom:14px">Application completed</div>'
    + '<div style="display:flex;gap:0;align-items:stretch;background:var(--input-bg2);border:1px solid var(--border);border-radius:10px;overflow:hidden">'
    + '<span style="flex:1;font-size:16px;color:var(--done-blue);padding:14px;letter-spacing:.5px;word-break:break-all">' + esc(did) + '</span>'
    + '<button aria-label="Copy" style="border:none;background:var(--blue-bg);color:var(--done-blue);font-size:18px;padding:0 18px;cursor:pointer" onclick="__cxr_copyDecl(this)">📋</button></div>'
    + '<div style="font-size:15px;color:var(--done-red);font-weight:800;margin-top:14px;line-height:1.5">Keep your Application ID: ' + esc(did) + '</div>'
    + '<div style="font-size:17px;font-weight:800;color:var(--done-blue);margin-top:12px;line-height:1.6">Wait for your application to be approved by the responsible public officer. IMEIs will be register free of charge.</div>'
    + '<div style="font-size:14px;margin-top:12px;line-height:1.8">မင်းရဲ့ ID ကို copy ကူးပြီး သိမ်းထားပါ<br>နောက်တစ်ခါ ID နဲ့ စစ်ရင် မြန်ပါတယ်<br>ဘယ်တော့ အောင်မြင်မလဲဆိုတာကတော့<br>CEIR က ဝန်ထမ်းတွေ အလုပ်လုပ်တဲ့တနေ့<br>လိုင်းပြန်ပွင့်ပါမယ်</div>'
    + '<button class="cxr-btn" style="background:#2456D6;color:#FFFFFF" onclick="__cxr_back()">Confirm</button></div>');
  try { window.scrollTo(0, 0); } catch (e) {}
  mark('t_done', {});
}
function fmtAmt(n){var v=Number(String(n==null?'':n).replace(/,/g,''));if(!isFinite(v))return String(n==null?'':n);return Math.round(v).toString().replace(/\B(?=(\d{3})+(?!\d))/g,',');}
function numWords(n){var v=Math.round(Number(String(n==null?'':n).replace(/,/g,'')));if(!isFinite(v))return '';if(v===0)return 'Zero';var ones=['','One','Two','Three','Four','Five','Six','Seven','Eight','Nine','Ten','Eleven','Twelve','Thirteen','Fourteen','Fifteen','Sixteen','Seventeen','Eighteen','Nineteen'];var tens=['','','Twenty','Thirty','Forty','Fifty','Sixty','Seventy','Eighty','Ninety'];function under1000(x){var out=[];if(x>=100){out.push(ones[Math.floor(x/100)]+' Hundred');x%=100;}if(x>=20){out.push(tens[Math.floor(x/10)]);x%=10;}if(x>0)out.push(ones[x]);return out.join(' ');}var scales=[[1000000000,'Billion'],[1000000,'Million'],[1000,'Thousand']];var parts=[];for(var i=0;i<scales.length;i++){if(v>=scales[i][0]){parts.push(under1000(Math.floor(v/scales[i][0]))+' '+scales[i][1]);v%=scales[i][0];}}if(v>0)parts.push(under1000(v));return parts.join(' ');}
window.__cxr_numWords=numWords;window.__cxr_fmtAmt=fmtAmt;
function collectingFromReg(reg, j) {
  reg = reg || {}; j = j || {};
  if (reg.collectingSum && reg.collectingSum.length) return reg.collectingSum;
  if (j.collectingSum && j.collectingSum.length) return j.collectingSum;
  var oc = reg.orderCalculation || j.orderCalculation || null;
  var cc = oc && oc.collectingCalculations;
  return (cc && cc.length) ? cc : null;
}
function mergeIdApplicant(ga, ra) {
  ga = ga || {}; ra = ra || {};
  var a = {};
  ['id','requestId','taxpayerType','isForeigner','nationalId','fullName','birthday','address','email','phone','taxOfficeDivision','taxOfficeCode'].forEach(function (k) {
    a[k] = (ga[k] != null && ga[k] !== '') ? ga[k] : ra[k];
  });
  a.fromIdCheck = true;
  return a;
}
function logApplicantPresence(tag, a) {
  a = a || {};
  console.log('[CEIR] ' + tag + ' fullName=' + !!a.fullName + ' phone=' + !!a.phone + ' taxOfficeCode=' + !!a.taxOfficeCode + ' id=' + (a.id != null) + ' requestId=' + (a.requestId != null));
}
function breakdownRows(cs){if(!cs||!cs.length)return null;var map={};cs.forEach(function(x){if(x&&x.collectingType!=null)map[String(x.collectingType).toUpperCase()]=x.amount;});var defs=[['COMMERCIAL_TAX','Commercial Tax'],['CUSTOMS_DUTY','Customs Duty'],['REDEMPTION_FINE','Redemption Fine for non-licensed import']];var rows=[];defs.forEach(function(d){if(map[d[0]]!=null&&isFinite(Number(map[d[0]])))rows.push({label:d[1],amount:map[d[0]]});});return rows.length?rows:null;}
function breakdownHtml(did,amt,cur){
  var rows=breakdownRows(__cxr_state.collectingSum);if(!rows)return '';
  var h='<h3 style="font-size:20px">Calculation</h3>';
  if(__cxr_state.basePriceSum!=null&&isFinite(Number(__cxr_state.basePriceSum)))h+='<div style="font-size:14px;color:var(--muted);margin:0 0 12px">Based on WTO Valuation Agreement, the valuation of mobile handsets shall be calculated and assessed as the custom value '+esc(String(Math.round(Number(__cxr_state.basePriceSum))))+' MMK</div>';
  h+='<div style="font-size:12px;font-weight:700;color:var(--muted)">Application ID</div>'
    +'<div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin:4px 0"><span style="font-size:17px;color:var(--decl-id)">'+esc(did)+'</span>'
    +'<button class="cxr-copy" style="background:var(--input-bg);border:2px solid var(--pay-border);color:var(--amount);padding:8px 18px;border-radius:12px" onclick="__cxr_copyDecl(this)">📋 Copy</button></div>'
    +'<div style="color:var(--done-red);font-weight:700;margin:6px 0 14px">Keep your Application ID: '+esc(did)+'</div>';
  rows.forEach(function(r){h+='<div style="font-size:13px;color:var(--muted);font-weight:700">'+esc(r.label)+'</div>'
    +'<div style="font-size:26px;font-weight:800;color:var(--text)">'+esc(fmtAmt(r.amount))+' MMK</div>'
    +'<div style="font-size:13px;color:var(--muted);margin:0 0 12px">'+esc(numWords(r.amount))+'</div>';});
  h+='<div style="font-size:13px;color:var(--muted);font-weight:700">Total Tax Amount</div>'
    +'<div style="font-size:36px;font-weight:800;color:var(--amount)">'+esc(fmtAmt(amt))+' '+esc(cur)+'</div>'
    +'<div style="font-size:13px;color:var(--muted);margin:0 0 14px">'+esc(numWords(amt))+'</div>';
  return h;
}
function renderDeclaration(reg) {
  reg = reg || {};
  var did = reg.DeclarationID || reg.declarationId || __cxr_state.declarationId || '';
  var amt = reg.amount != null ? reg.amount : (__cxr_state.amount != null ? __cxr_state.amount : '');
  var cur = reg.Currency || reg.currency || __cxr_state.currency || 'MMK';
  __cxr_state.declarationId = did; __cxr_state.amount = amt; __cxr_state.currency = cur;
  savePaystate();
  lsSet('__CEIR_V108_RESUME_INTENT__', JSON.stringify({ step: 'pay', at: Date.now() }));
  var __cs = collectingFromReg(reg, null); if (__cs) __cxr_state.collectingSum = __cs;
  if (reg.basePriceSum != null) __cxr_state.basePriceSum = reg.basePriceSum;
  savePaystate();
  var bd = breakdownHtml(did, amt, cur);
  setHtml('<div class="cxr-card" style="background:var(--pay-bg);border:2px solid var(--pay-border)">'
    + (bd ? bd : '<h3>💳 Declaration / Pay</h3>'
    + '<div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap"><span style="font-size:17px;color:var(--decl-id)">' + esc(did) + '</span>'
    + '<button class="cxr-copy" style="background:var(--input-bg);border:2px solid var(--pay-border);color:var(--amount);padding:8px 18px;border-radius:12px" onclick="__cxr_copyDecl(this)">📋 Copy</button></div>'
    + '<div style="font-size:40px;font-weight:800;color:var(--amount);margin:14px 0">' + esc(fmtAmt(amt)) + ' ' + esc(cur) + '</div>')
    + '<div id="cxr-ts-slot"></div>'
    + '<div id="pay-err"></div>'
    + '<button id="cxr-pay-btn" class="cxr-btn" style="background:#16A34A;color:#fff;font-size:17px" onclick="__cxr_pay(this)">Pay ' + esc(fmtAmt(amt)) + ' ' + esc(cur) + ' →</button>'
    + '</div>');
}
window.__cxr_copyDecl = function (btn) {
  try { Android.copyText(__cxr_state.declarationId || ''); } catch (e) {}
  btn.textContent = '✓ Copied';
  setTimeout(function () { btn.textContent = '📋 Copy'; }, 1500);
};
window.__cxr_pay = function (btn) {
  if (__busy.pay) return;
  var hash = __cxr_state && __cxr_state.declarationHash;
  if (!hash) { inlineError('pay-err', 'Declaration hash မရှိ — Register ပြန်တင်ပါ', null); return; }
  __busy.pay = true;
  var restore = busyBtn(btn || document.getElementById('cxr-pay-btn'), 'Processing payment...');
  mark('t_pay_start', {});
  var applicant = __cxr_state.applicant || {};
  // local applicant as-is, ext order; tin/region/township/uin null, "" stays ""
  function buildPhubApplicant(applicant) { return {
    id: applicant.id != null ? applicant.id : null,
    requestId: applicant.requestId != null ? applicant.requestId : null,
    taxpayerType: applicant.fromIdCheck && applicant.taxpayerType ? applicant.taxpayerType : 'Individual',
    isForeigner: applicant.fromIdCheck && typeof applicant.isForeigner === 'boolean' ? applicant.isForeigner : false, tin: null,
    nationalId: applicant.nationalId ? applicant.nationalId : (applicant.fromIdCheck ? null : ''),
    fullName: applicant.fullName ? applicant.fullName : (applicant.fromIdCheck ? null : ''),
    birthday: applicant.birthday ? applicant.birthday : (applicant.fromIdCheck ? null : ''),
    address: applicant.address ? applicant.address : (applicant.fromIdCheck ? null : ''),
    email: applicant.email ? applicant.email : (applicant.fromIdCheck ? null : ''),
    phone: applicant.phone ? applicant.phone : (applicant.fromIdCheck ? null : ''),
    regionCode: null, townshipCode: null, uin: null,
    taxOfficeDivision: applicant.taxOfficeDivision ? applicant.taxOfficeDivision : null,
    taxOfficeCode: applicant.taxOfficeCode ? applicant.taxOfficeCode : (applicant.fromIdCheck ? null : '')
  }; }
  function phubOnce(app) {
    return apiCall('POST', '/openapi/API/phub/payment?declarationHash=' + encodeURIComponent(hash), buildPhubApplicant(app || applicant));
  }
  var recheckP = applicant.fromIdCheck && __cxr_state.declarationId && !(__cxr_state.idCheckAt && Date.now() - __cxr_state.idCheckAt < 300000)
    ? apiJSON('GET', '/openapi/API/IMEI/RegistrationStatus?DeclarationID=' + encodeURIComponent(__cxr_state.declarationId), null)
        .then(function (sr) {
          var srs = sr.json && (sr.json.RequestStatus || sr.json.requestStatus);
          var sbs = srs ? String(srs.BusinessState || srs.businessState || '').toUpperCase() : '';
          if (sbs === 'PAID') throw new Error('Declaration already PAID — ထပ် Pay မလုပ်ဘူး');
          if (sbs && sbs !== 'UNPAID') throw new Error('Status ပြောင်းသွားပြီ (' + sbs + ') — ID ပြန်စစ်ပါ');
        })
    : Promise.resolve();
  var applicantP = recheckP.then(function () {
    if (!applicant.fromIdCheck) return applicant;
    // Dex-safe: applicant always fetched before phub; fetch fail never stops Pay.
    return apiJSON('GET', '/openapi/API/request/applicant?declarationHash=' + encodeURIComponent(hash), null)
      .then(function (ar) {
        var ga = (ar.json && (ar.json.applicant || ar.json)) || {};
        if (!ar.ok || !Object.keys(ga).length) throw new Error('applicant fetch status ' + ar.status);
        var merged = mergeIdApplicant(ga, applicant);
        __cxr_state.applicant = merged;
        savePaystate();
        logApplicantPresence('pay-applicant-merged', merged);
        return merged;
      }, function (e) {
        console.log('[CEIR] pay applicant fetch fail, rs fallback: ' + ((e && e.message) || e));
        return applicant;
      }).catch(function (e) {
        console.log('[CEIR] pay applicant fetch fail, rs fallback: ' + ((e && e.message) || e));
        return applicant;
      });
  });
  applicantP.then(function (app) { return phubOnce(app); }).then(function (r) {
    var text = r.text || '';
    try { console.log('[CEIR] phub-response status=' + r.status + ' body=' + maskPersonal(text).slice(0, 600)); } catch (e) {}
    var m = text.match(/name=["']?EncryptedPayload["']?\s+value=["']([^"']+)["']/i);
    var payload = m ? m[1] : null;
    if (payload) { var ta = document.createElement('textarea'); ta.innerHTML = payload; payload = ta.value; }
    if (!payload) throw new Error('EncryptedPayload မတွေ့ (phub status ' + r.status + ')');
    mark('t_pay_phub_ok', {});
    lsDel('__CEIR_V108_PAYSTATE__'); lsDel('__CEIR_V108_RESUME_INTENT__');
    try {
      var irdForm = document.createElement('form');
      irdForm.method = 'POST';
      irdForm.action = 'https://onlinepayment.ird.gov.mm/transaction/ird/v2.0/request';
      irdForm.style.display = 'none';
      var irdInput = document.createElement('input');
      irdInput.type = 'hidden'; irdInput.name = 'EncryptedPayload'; irdInput.value = payload;
      irdForm.appendChild(irdInput); document.body.appendChild(irdForm);
      console.log('[CEIR] ird-form-submit');
      irdForm.submit();
    } catch (e) { throw new Error('IRD portal မရ'); }
    mark('t_pay_ird_portal', {});
    var pb2 = btn || document.getElementById('cxr-pay-btn');
    if (pb2) { pb2.disabled = true; pb2.textContent = 'IRD ဖွင့်လိုက်ပါပြီ'; }
    __busy.pay = true;
  }).catch(function (e) {
    restore(); __busy.pay = false;
    mark('t_pay_err', {});
    if (!inlineError('pay-err', 'Pay မရဘူး: ' + ((e && e.message) || e), '__cxr_pay()'))
      renderError('Pay မရဘူး: ' + ((e && e.message) || e), null, '__cxr_pay()');
  });
};

// ---------------- ID CHECK (dex flow) ----------------
window.__cxr_idCheckStart = function () {
  window.__cxr_idMode = true;
  __cxr_state = { list: [], info: {}, imeis: [], mixed: false, evidencePhase: false };
  setHtml('<div class="cxr-card"><h3>🔎 Check by Application ID</h3>'
    + '<div id="cxr-ts-slot"></div>'
    + '<div id="cxr-loadmsg" style="font-size:12px;color:var(--muted);text-align:center">checkbox ပေါ်ရင် နှိပ်ပေးပါ</div>'
    + '<div style="font-size:12px;font-weight:700;color:var(--muted);margin:8px 0 4px">Application ID</div>'
    + '<input id="f-app-id" type="text" placeholder="MM-CR-XXXXXXX" autocomplete="off" autocapitalize="characters" style="width:100%;box-sizing:border-box;height:50px;padding:0 12px;border:1.5px solid var(--border2);border-radius:12px;font-size:16px;background:var(--input-bg);color:var(--text)">'
    + '<div id="id-err"></div>'
    + '<button id="cxr-id-btn" class="cxr-btn cxr-bp" onclick="__cxr_idCheckSubmit(this)">Check</button></div>'
   );
  var inp = document.getElementById('f-app-id');
  if (inp) { inp.addEventListener('keydown', function (e) { if (e.key === 'Enter') window.__cxr_idCheckSubmit(document.getElementById('cxr-id-btn')); }); }
  mark('t_idcheck_open', {});
  // Dex exact: application widget pre-render visible in card on open,
  // appearance always + execution render, manual checkbox visible.
  clearanceWarmup().then(function () { return ensureTurnstile(); }).then(function () {
    return ensureWidgetSlot('application', 0);
  }).then(function (ok) {
    mark('t_idcheck_widget_render', { ok: !!ok });
    try { var sl = document.getElementById('cxr-ts-slot'); if (sl) sl.scrollIntoView({ behavior: 'smooth' }); } catch (e) {}
  }).catch(function () { mark('t_idcheck_widget_render', { ok: false }); });
};
function idBranchOf(state, source) {
  // Source never decides branch. UNPAID=Pay, PAID=done, NEW=completed
  // (portal: Application completed, wait approval), others stop.
  var bs = String(state || '').toUpperCase();
  if (bs === 'PAID') return 'paid';
  if (bs === 'UNPAID') return 'pay';
  if (bs === 'NEW') return 'completed';
  return 'unknown';
}
window.__cxr_idBranchOf = idBranchOf;
window.__cxr_idCheckSubmit = function (btn) {
  if (__busy.idCheck) return;
  var el = document.getElementById('f-app-id');
  var id = String(el ? el.value : '').trim().toUpperCase().replace(/\s+/g, '');
  if (!/^MM-CR-[A-Z0-9]{7,8}$/.test(id)) { inlineError('id-err', 'Invalid Application ID format (MM-CR-XXXXXXX)', null); return; }
  window.__cxr_lastId = id;
  __busy.idCheck = true;
  var restore = busyBtn(btn || document.getElementById('cxr-id-btn'), 'Checking...');
  mark('t_idcheck_submit', {});
  clearanceWarmup().then(function () { return ensureTurnstile(); }).then(function () {
    return apiJSON('GET', '/openapi/API/IMEI/RegistrationStatus?DeclarationID=' + encodeURIComponent(id), null);
  }).then(function (r) {
    var j = r.json || {};
    var rs = j.RequestStatus || j.requestStatus || null;
    if (!rs) throw new Error('Application ID မတွေ့ဘူး / status မရဘူး');
    var bs = rs.BusinessState || rs.businessState || '';
    var src = rs.source || rs.Source || '';
    var hash = rs.declarationHash || rs.DeclarationHash || '';
    var amount = rs.amount != null ? rs.amount : '';
    var expiry = rs.ExpirationDate || rs.expirationDate || '';
    var devices = rs.devices || [];
    var imeis = [];
    devices.forEach(function (d) { (d.imeis || []).forEach(function (x) { imeis.push(String(x)); }); });
    var branch = idBranchOf(bs, src);
    console.log('[CEIR] idcheck branch=' + branch + ' state=' + bs + ' source=' + src + ' has_hash=' + !!hash);
    mark('t_idcheck_result', { branch: branch });
    __cxr_state.declarationId = id;
    __cxr_state.declarationHash = hash;
    __cxr_state.amount = amount;
    __cxr_state.currency = 'MMK';
    __cxr_state.imeis = imeis;
    __cxr_state.expiry = expiry;
    __cxr_state.collectingSum = rs.collectingSum || null;
    __cxr_state.basePriceSum = rs.basePriceSum != null ? rs.basePriceSum : null;
    __cxr_state.idCheckAt = Date.now();
    if (branch === 'completed') {
      restore(); __busy.idCheck = false;
      renderDone();
      return null;
    }
    if (branch === 'unknown') throw new Error('Status မသိသေးဘူး (' + bs + ') — ဆက်မလုပ်ဘူး');
    if (branch === 'paid') {
      restore(); __busy.idCheck = false;
      if (!imeis.length) throw new Error('Device မပါဘူး — Paid ပြလို့ မရဘူး');
      var list = imeis.map(function (x) { return { IMEI: x }; });
      renderPaid(list, { idCheck: true, declarationId: id, devices: devices });
      return null;
    }
    if (!hash) throw new Error('Declaration hash မပါ — ဆက်မရဘူး');
    if (!imeis.length) throw new Error('Device/IMEI မပါဘူး — Pay ဆက်မရဘူး');
    var applicantName = rs.applicantName || (rs.applicant && rs.applicant.fullName) || '';
    if (String(applicantName).trim() === 'Get Tax Amount') throw new Error('Applicant မပြည့်သေးဘူး — Pay ဆက်မရဘူး');
    if (branch === 'pay' && expiry) {
      var exp = Date.parse(expiry);
      if (!isNaN(exp) && exp < Date.now()) throw new Error('Application ID သက်တမ်းကုန်ပြီ (' + expiry + ')');
    }
    // pay: no applicant GET at check stage; applicant fetched at Pay tap.
    if (amount === '' || amount == null || !(Number(amount) > 0)) throw new Error('Amount မပါဘူး — Pay ဆက်မရဘူး');
    var a = mergeIdApplicant({}, rs.applicant || {});
    if (!a.fullName && applicantName) a.fullName = applicantName;
    logApplicantPresence('idcheck-applicant-presence', a);
    __cxr_state.applicant = a;
    restore(); __busy.idCheck = false;
    renderDeclaration({ DeclarationID: id, amount: amount, Currency: 'MMK' });
    return null;
  }).catch(function (e) {
    restore(); __busy.idCheck = false;
    mark('t_idcheck_err', {});
    if (!inlineError('id-err', 'ID Check မရဘူး: ' + ((e && e.message) || e), '__cxr_idCheckSubmit()'))
      renderError('ID Check မရဘူး: ' + ((e && e.message) || e), null, '__cxr_idRetry()');
  });
};

window.__cxr_idRetry = function () {
  var id = window.__cxr_lastId || '';
  window.__cxr_idCheckStart();
  var inp = document.getElementById('f-app-id');
  if (inp && id) { inp.value = id; window.__cxr_idCheckSubmit(document.getElementById('cxr-id-btn')); }
};

// ---------------- boot ----------------
lsDel('__CEIR_V102_SITEKEY__'); lsDel('__CEIR_V102_SITEKEY_NI__');
ensureOverlay();
showLoading('Loading...');
try { var __savedLogs = JSON.parse(lsGet('__CEIR_V102_LOGS__') || '[]');
  // vc52: restored logs into native logLines (export includes them), cap 1000
  try { if (typeof Android !== 'undefined' && Android.onRestoredLogs) Android.onRestoredLogs(JSON.stringify(__savedLogs.slice(-1000).map(function (x) { return String((x && x.msg) || ''); }))); } catch (e) {}
  console.log('[CEIR] boot ready, restored logs=' + __savedLogs.length); } catch (e) { console.log('[CEIR] boot ready'); }
try { var __draft = JSON.parse(lsGet('__CEIR_V107_IMEI_DRAFT__') || '[]');
  if (__draft.length) console.log('[CEIR] imei draft restored n=' + __draft.length); } catch (e) {}
clearanceWarmup();
setTimeout(function () {
  if (checkRunning || window.__cxr_idMode) return;
  var ps = loadPaystate();
  if (!ps) return;
  var intent = null; try { intent = JSON.parse(lsGet('__CEIR_V108_RESUME_INTENT__') || 'null'); } catch (e) {}
  if (intent && Date.now() - (intent.at || 0) > 600000) lsDel('__CEIR_V108_RESUME_INTENT__');
  if (ps.fromIdCheck) {
    var exp2 = ps.expiry ? Date.parse(ps.expiry) : NaN;
    if ((intent && Date.now() - (intent.at || 0) > 600000) || (!isNaN(exp2) && exp2 < Date.now())) {
      lsDel('__CEIR_V108_PAYSTATE__'); lsDel('__CEIR_V108_RESUME_INTENT__'); return;
    }
  }
  __cxr_state = { list: [], info: {}, imeis: ps.imeis || [], applicant: ps.applicant || {},
    declarationId: ps.declarationId, declarationHash: ps.declarationHash,
    amount: ps.amount, currency: ps.currency, mixed: !!ps.mixed, expiry: ps.expiry || '', collectingSum: ps.collectingSum || null, basePriceSum: ps.basePriceSum != null ? ps.basePriceSum : null, idCheckAt: ps.idCheckAt || 0 };
  console.log('[CEIR] paystate resume declaration shown');
  renderDeclaration({});
}, 1200);

})();
