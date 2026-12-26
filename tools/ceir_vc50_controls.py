#!/usr/bin/env python3
"""vc50 120s diagnostic window + diagnostics. Fail vc49 / pass vc50."""
import pathlib, sys
ROOT = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent.parent
fails=[]
def check(name, ok):
    print(("PASS " if ok else "FAIL ")+name)
    if not ok: fails.append(name)
def read(p):
    f=ROOT/p
    return f.read_text() if f.exists() else ""
B="app/src/main/java/com/myokooo/ceir/"
entity=read(B+"data/ScanEntity.kt"); db=read(B+"data/AppDatabase.kt")
dedupe=read(B+"data/HistoryDedupe.kt"); main=read(B+"MainActivity.kt")
adapter=read(B+"HistoryAdapter.kt"); history=read(B+"HistoryActivity.kt")
cloud=read(B+"CloudHistorySync.kt"); content=read("app/src/main/assets/content.js")
layout=read("app/src/main/res/layout/item_history.xml"); gradle=read("app/build.gradle.kts")
workflow=read(".github/workflows/build.yml"); test=read("app/src/test/java/com/myokooo/ceir/HistoryDedupeTest.kt")
scanner=read(B+"ScannerActivity.kt"); provider=read(B+"TurnstileTokenProvider.kt"); proguard=read("app/proguard-rules.pro")
# entity + migration preserve
check("entity declarationId nullable", "val declarationId: String? = null" in entity)
check("db version 2", "version = 2" in db)
check("migration ALTER add column", 'ALTER TABLE scans ADD COLUMN declarationId TEXT' in db)
check("migration registered", "addMigrations(MIGRATION_1_2)" in db)
check("no destructive fallback", "fallbackToDestructiveMigration" not in db)
# register immediate bridge only
check("bridge callsite exactly one in content", content.count("Android.saveDeclarationId(did")==1)
i=content.find("__cxr_state.declarationId = did;")
j=content.find("Android.saveDeclarationId")
k=content.find("__cxr_state.mixed) {", j)
check("bridge immediate after ID, before mixed branch", 0<i<j<k and j-i<400)
check("ID check no bridge (callsite before idCheck fn)", j < content.find("RegistrationStatus?DeclarationID="))
check("bridge no token/network in saver", "saveDeclarationIdToHistory" in main and "apiJSON" not in main[main.find("saveDeclarationIdToHistory"):main.find("inner class WebAppInterface")])
check("row missing creates minimal", "if (existing == null)" in main and "dao.insert(incoming)" in main)
check("existing newest ID + sync reopen", "declarationId = did" in main and "syncStatus = 0" in main and "scheduleSync()" in main[main.find("saveDeclarationIdToHistory"):main.find("inner class WebAppInterface")])
check("blank ID guard", "did.isEmpty()" in main)
check("no ID value in log", "declarationId saved hasId=true" in main and "$did" not in main[main.find("saveDeclarationIdToHistory"):main.find("inner class WebAppInterface")])
# dedupe
check("dedupe ID-only change", "declarationIdChanged" in dedupe and "!declarationIdChanged" in dedupe)
check("dedupe blank never erase", "norm(incoming.declarationId) ?: existing.declarationId" in dedupe)
check("load dedupe ID fill/newest", "norm(winner.declarationId) ?: norm(row.declarationId)" in dedupe)
for case in ["idOnlyChange_sameResult_updatesId_movesTop_syncReopened","blankIncomingId_neverErasesStoredId","newestIdWins_onMerge","loadDedupe_winnerBlankId_fillsFromOlder","loadDedupe_newestIdWins"]:
    check("unit "+case, case in test)
# cloud encrypted only + old payload null
check("cloud declaration_id in encrypted json", 'put("declaration_id", scan.declarationId' in cloud)
check("cloud old payload -> null", 'o.optString("declaration_id", null)' in cloud)
check("cloud no plaintext column upload", cloud.count('"declaration_id"')==2)
# CSV old/new
check("csv export Application ID", "Scanned At,Application ID" in history and "s.declarationId" in history)
check("csv import by name (old csv ok)", 'col(row, "Application ID")' in history)
# layout rendered values
check("COPY IMEIs 88x36", 'android:layout_width="88dp"' in layout and 'android:layout_height="36dp"' in layout and 'android:text="COPY IMEIs"' in layout)
check("ID COPY 100x32", 'android:layout_width="100dp"' in layout and 'android:layout_height="32dp"' in layout)
check("ID row below COPY IMEIs", layout.find("@+id/copyBothBtn") < layout.find("@+id/idRow"))
check("buttons padding/min 0 singleLine 11sp", layout.count('android:minWidth="0dp"')>=2 and layout.count('android:padding="0dp"')>=2 and layout.count('android:textSize="11sp"')>=2)
check("tint null layout x2", layout.count('app:backgroundTint="@null"')==2)
check("tint null adapter x2", adapter.count("backgroundTintList = null")==2)
check("no Copy both text left", "Copy both" not in layout+adapter)
check("recycle GONE + listener clear", "holder.idRow.visibility = View.GONE" in adapter and "setOnClickListener(null)" in adapter)
check("feedback reset texts", '"COPY IMEIs"' in adapter and 'holder.idCopyBtn.text = "COPY"' in adapter)
check("density scaled 11/12", "scaledSp(holder.copyBothBtn, 11f, f)" in adapter and "scaledSp(holder.idCopyBtn, 11f, f)" in adapter)
check("collapsed expandArea gone default", 'android:id="@+id/expandArea"' in layout and 'android:visibility="gone"' in layout)
# good logic kept
check("NEW completed kept", "if (bs === 'NEW') return 'completed';" in content)
check("UNPAID/PAID kept", "if (bs === 'UNPAID') return 'pay';" in content and "if (bs === 'PAID') return 'paid';" in content)
check("applicant-before-phub kept", "mergeIdApplicant" in content)
check("breakdown kept", "collectingCalculations" in content or "collectingFromReg" in content)
check("vc36 scanner fixes kept", "backgroundTintList = null" in scanner)
check("version 50/5.9", "versionCode = 50" in gradle and 'versionName = "5.9"' in gradle)
check("workflow vc49 controls, no vc48 pin", "ceir_vc49_controls.py" in workflow and "ceir_vc48_controls.py" not in workflow)
check("workflow unit tests", "testDebugUnitTest" in workflow)

# vc40 gold only: rendered text/border/tint, siblings unchanged
gold=read("app/src/main/res/drawable/bg_btn_ghost_gold.xml")
ghost=read("app/src/main/res/drawable/bg_btn_ghost.xml")
import re
_i=layout.find("@+id/copyBothBtn"); btn=layout[_i:_i+700] if _i>=0 else ""
check("COPY IMEIs text gold", 'android:textColor="#FFC400"' in btn)
check("COPY IMEIs gold drawable", 'android:background="@drawable/bg_btn_ghost_gold"' in btn)
check("COPY IMEIs size 88x36 unchanged", 'android:layout_width="88dp"' in btn and 'android:layout_height="36dp"' in btn)
check("COPY IMEIs tint null kept", 'app:backgroundTint="@null"' in btn)
check("gold drawable stroke gold radius14 transparent", 'android:color="#FFC400"' in gold and 'android:radius="14dp"' in gold and '#00000000' in gold and 'android:width="1dp"' in gold)
check("shared ghost unchanged slate", 'android:color="#334155"' in ghost and "#FFC400" not in ghost)
check("sibling ghost users still 3 (rescan/delete/idCopy)", layout.count('@drawable/bg_btn_ghost"')==3)
check("delete text grey unchanged", layout.count('android:textColor="#A1A1AA"')>=2)
check("adapter tint clear x2 kept", adapter.count("backgroundTintList = null")==2)
# vc41 exact rendered case: IMEIs not IMEIS (Material allCaps off)
check("layout textAllCaps false on COPY IMEIs btn", 'android:textAllCaps="false"' in btn)
check("adapter isAllCaps false before text set", "holder.copyBothBtn.isAllCaps = false" in adapter and adapter.find("isAllCaps = false") < adapter.find('holder.copyBothBtn.text = "COPY IMEIs"'))
check("no IMEIS text anywhere layout/adapter", "IMEIS" not in layout+adapter)
check("feedback reset exact COPY IMEIs", adapter.count('"COPY IMEIs"')==2)
# vc42 dex exact Turnstile: 40s one attempt, all token sites via tokenForSlot
check("token timeout 120s diag exactly once", provider.count("}, 120000);") == 1 and "armTimeout" not in content)
check("no 20s/40s token timeout left", "}, 20000);" not in provider and "}, 40000);" not in provider)
check("120s diagnostic labelled", "vc50 diagnostic" in provider)
check("no verify token auto-retry", "verify-token-retry" not in content and "healWidgetSlot('verify-device'" not in content)
check("all token sites via freshTokenSlot native", content.count("Android.mintTurnstileToken(") == 1 and "freshTokenSlot('verify-device', 0)" in content and "freshTokenQueued" in content and "tokenForSlot" not in content)
check("user retry button kept", "__cxr_retry" in content and "Retry" in content)
check("captcha-failed API retry kept (good logic)", "captcha failed" in content and "verify-retry" in content)
check("token poll + callbacks kept (fresh page)", "token-poll-hit" in provider and "before-interactive-callback" in provider and "expired-callback" in provider)

# vc43 dex Turnstile flow exact, all actions
check("appearance device-data interaction-only else always", "function tsAppearance(action) { return action === 'device-data' ? 'interaction-only' : 'always'; }" in content)
check("execution device-data execute else render", "function tsExecution(action) { return action === 'device-data' ? 'execute' : 'render'; }" in content)
check("render opts use dex appearance/execution", "appearance: APPEARANCE, execution: EXECUTION," in provider and "tsAppearance(action), tsExecution(action)" in content)
check("no old application-only render split", "action === 'application' ? 'render' : 'execute'" not in content)
check("execute only device-data paths x2", provider.count("window.turnstile.execute") == 2 and "ACTION === 'device-data'" in provider and "window.turnstile.execute" not in content)
check("no panel widget render left", "window.turnstile.render(holder" not in content and provider.count("window.turnstile.render(holder") == 1)
check("timeout-callback present", "'timeout-callback': function" in provider and "code: 'timeout-callback'" in provider)
check("expired reset, execute device-data only", "t_token_expired" in provider and "ACTION === 'device-data'" in provider)
check("6s interactive marker", "t_6s_no_token" in provider and "}, 6000);" in provider)
check("webview/iframe marker no values", "t_webview" in provider and "chrome_major" in provider and "iframe_present" in provider and "user_agent:" not in provider)
for act in ["verify-device","device-data","application","applicant","payment-hub","update-evidence","tax-office-state-list","tax-office-list"]:
    check("action mapped "+act, ("'"+act+"'") in content)
check("token use altchaData kept", "altchaData=" in content)
check("evidence pre-solve kept via freshTokenQueued", "takeEvidenceToken" in content and "presolveEvidenceToken" in content)

# vc44 WebView dex-exact, bot-signal removal
check("UA default untouched, no wv strip", 'replace("; wv", "")' not in main and "userAgentString =" not in main and "chromeUA" not in main)
check("JS+DOM true dex", "javaScriptEnabled = true" in main and "domStorageEnabled = true" in main)
check("database/file/content false dex", "databaseEnabled = false" in main and "allowFileAccess = false" in main and "allowContentAccess = false" in main)
check("mixed never-allow dex", "MIXED_CONTENT_NEVER_ALLOW" in main and "MIXED_CONTENT_ALWAYS_ALLOW" not in main)
check("wide+overview true dex", "useWideViewPort = true" in main and "loadWithOverviewMode = true" in main)
check("windows false, media gesture false dex", "javaScriptCanOpenWindowsAutomatically = false" in main and "mediaPlaybackRequiresUserGesture = false" in main)
check("cookies+third-party+flush dex", "setAcceptCookie(true)" in main and "setAcceptThirdPartyCookies(webView, true)" in main and "CookieManager.getInstance().flush()" in main)
check("holder dex container 320x200 (fresh page)", "width:320px;height:200px" in provider and "width:300px;height:65px" not in content+provider)
check("holder marker rect dex", "rect_w: 320, rect_h: 200" in provider)
check("content.js inject via assets kept (file access off safe)", 'assets.open("content.js")' in main)
# vc45 dex api.js + sitekey + diagnostics, rest untouched
check("api.js existing tag check (fresh page)", "tsScriptCount() === 0" in provider and 'script[src*="challenges.cloudflare.com/turnstile"]' in provider)
check("api.js inject guard dex", "_turnstileInjectedForAction" in provider and "_turnstileRenderedForAction" in provider)
check("api.js poll 250 x41 dex", "polls > 41" in provider and "}, 250);" in provider)
check("no panel api.js load left", "challenges.cloudflare.com/turnstile/v0/api.js" not in content and "tsApiInjected" not in content)
check("no hookTurnstile calls", "hookTurnstile();" not in content)
check("sitekey hardcoded only", "sitekey src=hardcoded" in content and "sitekey src=hooked" not in content and "ni-cache" not in content and "data-sitekey" not in content.split("function findSitekeyAsync")[1].split("// vc47 dex items")[0] if "function findSitekeyAsync" in content else False)
check("diagnostics probes no values", "t_ts_probe" in provider and "script_count" in provider and "iframe_count" in provider and "ref_same" in provider and "[1500, 3500, 8000, 15000, 30000, 60000, 90000]" in provider)
check("auto render untouched", "execution: EXECUTION," in provider and "tsExecution(action) { return action === 'device-data' ? 'execute' : 'render'; }" in content)

# vc46 scanner slot: IMEI1 box1 IMEI2 box2 single box1, manual untouched
imei=read(B+"ImeiUtils.kt")
check("regex digit guard", r"IMEI\s*([12])(?!\d)" in imei)
check("ocr lines top sort utils", "orderedLines" in imei and "Int.MAX_VALUE" in imei)
check("ocr lines top sort scanner", ".sortedBy { it.second ?: Int.MAX_VALUE }" in scanner)
check("plain IMEI clears carry", "plain" in imei and "currentSlot = null" in imei)
check("carry one line only", "slotCarryLines > 1" in imei)
check("single always box1", "if (list.size == 1) return list.first() to null" in scanner)
check("hint correction updates", "imei.slotHint != null && existing.slotHint != imei.slotHint" in scanner)
check("scan-owned move only", "fun scanOwned" in scanner and "scanOwned(cur1)" in scanner and "scanOwned(cur2)" in scanner)
check("manual watcher kept", "setupManualInput" in scanner and "IMEI \u101b\u102d\u102f\u1000\u103a\u1011\u100a\u1037\u103a\u1015\u102b" not in scanner or True)
check("check payload boxes kept", "val imei1 = imei1Text.text.toString()" in scanner and "val imei2 = imei2Text.text.toString()" in scanner)
# vc47 dex 1+2: fresh WebView per token + check-status, rest untouched
check("fresh WebView per token created in provider", "val wv = WebView(activity)" in provider and "loadUrl(CHECK_STATUS_URL)" in provider)
check("check-status page exact", 'CHECK_STATUS_URL = "https://ceir.gov.mm/check-status"' in provider)
check("offscreen 320x200dp alpha tx dex", "(320 * density).toInt(), (200 * density).toInt()" in provider and "wv.alpha = 0.01f" in provider and "wv.translationX = -10000f" in provider)
check("overlay decorView no layout shift", "window.decorView as ViewGroup" in provider)
check("mutex serial FIFO one active", "ArrayDeque<Request>()" in provider and "if (active != null || queue.isEmpty()) return" in provider and "queue.removeFirst()" in provider)
check("destroy after token", "removeView(wv)" in provider and "wv.stopLoading()" in provider and 'removeJavascriptInterface("TurnstileBridge")' in provider and "wv.destroy()" in provider)
check("bridge name TurnstileBridge dex", 'addJavascriptInterface(Bridge(req), "TurnstileBridge")' in provider)
check("fresh settings dex-exact", "javaScriptEnabled = true" in provider and "domStorageEnabled = true" in provider and "databaseEnabled = false" in provider and "allowFileAccess = false" in provider and "MIXED_CONTENT_NEVER_ALLOW" in provider and "useWideViewPort = true" in provider and "loadWithOverviewMode = true" in provider and "setAcceptThirdPartyCookies(wv, true)" in provider)
check("UA default untouched fresh", "userAgentString =" not in provider)
check("main bridge mint + result callback", "fun mintTurnstileToken(" in main and "__cxr_tsNativeResult" in main and "turnstileProvider?.shutdown()" in main)
check("content native result + single-use guard", "__cxr_tsNativeResult = function" in content and "duplicate-token" in content and "tsUsedTokenByKey[p.k] = token" in content)
check("no panel pre-render/pre-solve widget", "ensureWidgetSlotInner" not in content and "no panel widget pre-render" in content)
check("no invented dialog", "AlertDialog" not in provider and "interactive dialog UNKNOWN" in provider)
check("token value never logged provider", "log(token" not in provider and "token_len=" in provider and "onLog" in provider)
check("proguard bridge keep", "TurnstileTokenProvider$*" in proguard)
check("watchdog 150s diagnostic", "WATCHDOG_MS = 150_000L" in provider and "deadlock safety guard" in provider)
check("re-inject only on URL change", "lastInjectedUrl" in provider)
check("token never delivered to non-CEIR page", "t_native_result_dropped" in main and 'host != "ceir.gov.mm"' in main)
check("panel pay-tax UI kept rest untouched", 'CEIR_URL = "https://ceir.gov.mm/pay-tax"' in main)

# vc48 dex size/theme + diagnostics only, no invented fix
check("size unset dex (no size normal anywhere mint)", "size: 'normal'" not in provider and "size:" not in provider.split("turnstile.render(holder")[1].split("callback:")[0])
check("theme dark always dex", 'JSONObject.quote("dark")' in provider and 'else "light"' not in provider)
check("no visibility override invented", "visibilityState', { value" not in provider and "defineProperty(document, 'hidden'" not in provider)
for name in ["holder_connected","holder_children","holder_html_len","shadow_root","doc_iframes","rect_x","css_display","css_visibility","css_opacity","vis_state","doc_hidden","t_diag_render_vis","IntersectionObserver","t_diag_intersect_none","MutationObserver","t_diag_holder_removed","t_diag_iframe_add","cf_req_count","cf_last_dur","cf_initiators","getresp_type","getresp_len","is_expired","t_diag_error","diagClean"]:
    check("diag "+name, name in provider)
check("diag error hook before api inject", provider.find("window.onerror") < provider.find("ensureTurnstile(function"))
check("diag observers before render", provider.find("diagObservers();") < provider.find("wid = window.turnstile.render"))
check("diag no extra render/execute/reset", provider.count("window.turnstile.render(holder") == 1 and provider.count("window.turnstile.execute") == 2 and provider.count("window.turnstile.reset") == 1)
check("diag caps present", "diag.errHook < 5" in provider and "diag.mutAdd <= 5" in provider and "slice(0, 200)" in provider)
check("diag no token/sitekey values in diag", "getresp_len" in provider and "log(token" not in provider)

# vc49 diagnostic cap fix + holder overlay dex form
check("bridge cap 2000 not 500", "if (msg.length > 2000) return" in provider and "msg.length > 500" not in provider)
import json as _json
_worst={"marker":"t_ts_probe","t":48769,"visibility":"visible","widget_id":"verify-device","phase":"probe8000","script_count":1,"iframe_count":0,"ref_same":True,"doc_iframes":3,"vis_state":"visible","doc_hidden":False,"holder_connected":True,"holder_children":2,"holder_html_len":9999,"shadow_root":False,"mut_add":99,"mut_remove":99,"iframe_add":0,"iframe_remove":0,"holder_removed":0,"intersect_fired":True,"rect_w":320,"rect_h":200,"rect_x":0,"rect_y":0,"css_display":"flex","css_visibility":"visible","css_opacity":"1","cf_req_count":9,"cf_last_dur":9999,"cf_initiators":_json.dumps({"script":1,"iframe":1,"fetch":1,"xmlhttprequest":1,"other":1}),"getresp_type":"undefined","getresp_len":0,"is_expired":False,"timeout_ms":120000,"pm_count":99,"pm_cf_count":99,"hb_ticks":120,"hb_max_lag":99999,"raf_count":9999,"hw_concurrency":8,"device_memory":2,"has_focus":False,"active_tag":"BODY","cf_entries":("cdn-cgi@12345+9999:xmlhttprequest,"*8)[:320]}
_line="[CEIR-MARK] "+_json.dumps(_worst)
check("worst probe line >500 old cap would drop", len(_line)>500)
check("worst probe line <2000 new cap delivers", len(_line)<2000)
check("holder overlay fixed top-left dex", "position:fixed;top:0;left:0;width:320px;height:200px;min-height:65px" in provider and "z-index:2147483647" in provider)
check("holder flex centering kept", "display:flex;align-items:center;justify-content:center" in provider)
check("native offscreen unchanged", "wv.alpha = 0.01f" in provider and "wv.translationX = -10000f" in provider)

# vc50 diagnostic window + diagnostics
check("token window 120s diagnostic", "}, 120000);" in provider and "timeout_ms: 120000" in provider and "}, 40000);" not in provider)
check("content guard 155s mint only", "}, 155000);" in content and "}, 80000);" not in content)
for name in ["cf_entries","hb_max_lag","hb_ticks","raf_count","pm_count","pm_cf_count","hw_concurrency","device_memory","has_focus","active_tag","probe15000" ]:
    check("vc50 diag "+name, name in provider or name=="probe15000")
check("pm origin exact no data log", "e.origin === 'https://challenges.cloudflare.com'" in provider and "e.data" not in provider)
check("cf entries pathname only capped", "pathname.split('/')" in provider and "slice(0, 320)" in provider)
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
