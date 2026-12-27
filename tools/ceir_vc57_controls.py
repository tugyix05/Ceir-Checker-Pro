#!/usr/bin/env python3
"""vc57 widget-size holder controls. New fail vc56/pass vc57; guards pass both."""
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
main=read(B+"MainActivity.kt"); provider=read(B+"TurnstileTokenProvider.kt")
content=read("app/src/main/assets/content.js"); gradle=read("app/build.gradle.kts")
workflow=read(".github/workflows/build.yml"); adapter=read(B+"HistoryAdapter.kt")
layout=read("app/src/main/res/layout/item_history.xml")
check("version 57/6.6", "versionCode = 57" in gradle and 'versionName = "6.6"' in gradle)
check("workflow vc57 controls", "ceir_vc57_controls.py" in workflow and "ceir_vc56_controls" not in workflow)
# NEW routing
check("NEW routing gate", "function isCheckAction(action) { return action === 'verify-device' || action === 'device-data'; }" in content and "if (!isCheckAction(action))" in content and "ensureWidgetSlotPanel(action, slot)" in content)
check("NEW non-check panel all", all(x in content for x in ["'register-request'","'payment-hub'","'applicant'","'check-unpaid'","'tax-office-state-list'","'tax-office-list'","'update-evidence'","'application'"]) and "function tokenForSlot(action, slot)" in content)
check("NEW check native kept", "Android.mintTurnstileToken(reqId, action, key" in content and "turnstile-native-fresh" in content)
# NEW font gate
check("NEW font gate 13/15", "__FONT_PX__" in provider and 'req.action == "verify-device" || req.action == "device-data") "13" else "15"' in provider and "font-size:__FONT_PX__px" in provider and "font-size:15px" not in provider)
# NEW tsSlotStatus gate split
check("NEW tsSlotStatus split gate", "if (!isCheckAction(String(action || '').split('#')[0])) return;" in content)
# NEW timeout/poll
check("NEW panel timeout120 poll480", "armTimeout(120000)" in content and "polls > 480" in content and "armTimeout(40000)" not in content)
# NEW holder exact no cover
holder_line = [l for l in content.splitlines() if "holder.style.cssText" in l]
check("NEW holder widget-size exact", holder_line == ["      holder.style.cssText = 'width:300px;max-width:100%;min-height:65px;height:auto;margin:0 auto;display:flex;align-items:center;justify-content:center;';"] and "slotEl.appendChild(holder)" in content)
check("NEW no 200/margin10 panel holder", "height:200px" not in content and "margin:10px auto" not in content)
check("NEW size normal only", "size: 'normal'" in content and "size: 'flexible'" not in content and "size: 'compact'" not in content)
check("NEW holder no cover", all(x not in (holder_line[0] if holder_line else "") for x in ["position","z-index","background","border","overflow"]))
ts = content[content.find("function tsSlotStatus"):content.find("function tsSlotStatus")+400]
check("NEW tsSlotStatus non-check no write", "if (!isCheckAction(String(action || '').split('#')[0])) return;" in ts)
# NEW slot-missing no showLoading in inner
inner = content[content.find("function ensureWidgetSlotInner"):content.find("function tokenForSlot")]
check("NEW slot-missing resolve false", "if (!slotEl) { resolve(false); return; }" in inner and "showLoading" not in inner)
# NEW onChecking wrap panel
check("NEW panel onChecking wrap", content.count("Android.onChecking(true)")>=2 and "__panelP" in content)
# NEW stale skip
check("NEW stale getResponse skip", "var stalePre = false;" in content and "if (action === 'application' && !stalePre)" in content)
# NEW api load inner + flag reset
check("NEW api load inner flag reset", "return loadPanelTurnstile().then" in inner and "window._turnstileInjectedForAction = false; resolve(false)" in content and "polls > 480" in content)
# NEW checkbox scroll
check("NEW checkbox scroll", "before-interactive-callback" in content and "scrollIntoView({behavior:'smooth'})" in content)
# GUARDS pass both (vc55 form, adjusted font/one-text)
check("GUARD 4 slots", content.count('<div id="cxr-ts-slot">')==4 and "function tsSlotStatus" in content)
check("GUARD timer set", "600_000" in main and "}, 120000);" in provider and "attempts > 480" in provider and "270_000" in provider)
check("GUARD retry list", all(x in provider for x in ['"110600"','"110620"','"200500"','"timeout"','"api-not-ready"','"render-gone"']) and 'startsWith("300")' in provider and 'startsWith("600")' in provider)
check("GUARD register no-resend back", "register uncertain no-resend" in content and "mintingCount.incrementAndGet()" in main)
check("GUARD overlay bg one text", "#0F172A" not in provider and '"#0A0A0B"' in provider and provider.count("Verify you are human — checkbox ပေါ်ရင် နှိပ်ပါ")==1)
check("GUARD 6s dialog check", provider.count("TurnstileBridge.onInteractive()")==1 and "}, 6000);" in provider)
check("GUARD COPY IMEIs", '"COPY IMEIs"' in adapter and "COPY IMEIS" not in adapter and 'android:textAllCaps="false"' in layout)
check("GUARD altchaData", "altchaData=" in content and "CHECK_STATUS_URL" in provider)
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
