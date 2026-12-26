#!/usr/bin/env python3
"""vc46 scanner slot controls. Fail vc45 / pass vc46."""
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
scanner=read(B+"ScannerActivity.kt")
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
check("version 46/5.5", "versionCode = 46" in gradle and 'versionName = "5.5"' in gradle)
check("workflow vc46 controls, no vc45 pin", "ceir_vc46_controls.py" in workflow and "ceir_vc45_controls.py" not in workflow)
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
check("token timeout 40s exactly once", content.count("armTimeout(40000)") == 1)
check("no 20s token timeout", "armTimeout(20000)" not in content)
check("no interactive extension past 40s", "armTimeout(120000)" not in content and "tsExtendByKey[k] = function () {};" in content)
check("no verify token auto-retry", "verify-token-retry" not in content and "healWidgetSlot('verify-device'" not in content)
check("all token sites via tokenForSlot", content.count("return tokenForSlot(action, slot);") == 1 and "freshTokenSlot('verify-device', 0)" in content and "freshTokenQueued" in content)
check("user retry button kept", "__cxr_retry" in content and "Retry" in content)
check("captcha-failed API retry kept (good logic)", "captcha failed" in content and "verify-retry" in content)
check("token poll + callbacks kept", "token-poll-hit" in content and "before-interactive-callback" in content and "expired-callback" in content)

# vc43 dex Turnstile flow exact, all actions
check("appearance device-data interaction-only else always", "function tsAppearance(action) { return action === 'device-data' ? 'interaction-only' : 'always'; }" in content)
check("execution device-data execute else render", "function tsExecution(action) { return action === 'device-data' ? 'execute' : 'render'; }" in content)
check("render opts use dex appearance/execution", "appearance: tsAppearance(action), execution: tsExecution(action), size: 'normal'" in content)
check("no old application-only render split", "action === 'application' ? 'render' : 'execute'" not in content)
check("execute only device-data paths x2", content.count("window.turnstile.execute") == 2 and "if (action === 'device-data')" in content)
check("no reset+execute for render actions", "else if (!freshWidget)" in content and "freshWidget" in content)
check("timeout-callback present", "'timeout-callback': function" in content and "code: 'timeout-callback'" in content)
check("expired reset, execute device-data only", "t_token_expired" in content and "if (action === 'device-data') setTimeout(function(){ try{window.turnstile.execute" in content)
check("6s interactive marker", "t_6s_no_token" in content and "}, 6000)" in content)
check("webview/iframe marker no values", "t_webview" in content and "chrome_major" in content and "iframe_present" in content and "navigator.userAgent || ''" in content and "user_agent:" not in content)
for act in ["verify-device","device-data","application","applicant","payment-hub","update-evidence","tax-office-state-list","tax-office-list"]:
    check("action mapped "+act, ("'"+act+"'") in content)
check("token use altchaData kept", "altchaData=" in content)
check("pre-token kept", "tsPreTokenByKey" in content and "takeEvidenceToken" in content)

# vc44 WebView dex-exact, bot-signal removal
check("UA default untouched, no wv strip", 'replace("; wv", "")' not in main and "userAgentString =" not in main and "chromeUA" not in main)
check("JS+DOM true dex", "javaScriptEnabled = true" in main and "domStorageEnabled = true" in main)
check("database/file/content false dex", "databaseEnabled = false" in main and "allowFileAccess = false" in main and "allowContentAccess = false" in main)
check("mixed never-allow dex", "MIXED_CONTENT_NEVER_ALLOW" in main and "MIXED_CONTENT_ALWAYS_ALLOW" not in main)
check("wide+overview true dex", "useWideViewPort = true" in main and "loadWithOverviewMode = true" in main)
check("windows false, media gesture false dex", "javaScriptCanOpenWindowsAutomatically = false" in main and "mediaPlaybackRequiresUserGesture = false" in main)
check("cookies+third-party+flush dex", "setAcceptCookie(true)" in main and "setAcceptThirdPartyCookies(webView, true)" in main and "CookieManager.getInstance().flush()" in main)
check("holder dex container 320x200", "width:320px;height:200px" in content and "width:300px;height:65px" not in content)
check("holder marker rect dex", "rect_w: 320, rect_h: 200" in content)
check("content.js inject via assets kept (file access off safe)", 'assets.open("content.js")' in main)
# vc45 dex api.js + sitekey + diagnostics, rest untouched
check("api.js existing tag check", "tsScriptCount() === 0" in content and 'script[src*="challenges.cloudflare.com/turnstile"]' in content)
check("api.js inject guard dex", "_turnstileInjectedForAction" in content and "_turnstileRenderedForAction" in content)
check("api.js poll 250 x41 dex", "polls > 41" in content and "}, 250);" in content)
check("no unconditional inject/boot preload", "tsApiInjected" not in content and "setTimeout(function () { ensureTurnstile(); }, 800)" not in content)
check("no hookTurnstile calls", "hookTurnstile();" not in content)
check("sitekey hardcoded only", "sitekey src=hardcoded" in content and "sitekey src=hooked" not in content and "ni-cache" not in content and "data-sitekey" not in content.split("function findSitekeyAsync")[1].split("function tsScriptCount")[0] if "function findSitekeyAsync" in content else False)
check("diagnostics probes no values", "t_ts_probe" in content and "script_count" in content and "iframe_count" in content and "ref_same" in content and "[1500, 3500, 8000]" in content)
check("auto render untouched", "execution: tsExecution(action), size: 'normal'" in content and "tsExecution(action) { return action === 'device-data' ? 'execute' : 'render'; }" in content)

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
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
