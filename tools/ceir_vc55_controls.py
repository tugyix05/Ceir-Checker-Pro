#!/usr/bin/env python3
"""vc55 mockup one-text + lesson controls.
New 5 fail vc54/pass vc55: bg match, one text, no title/status,
light contrast, mockup (theme/scrollbar/no-padding).
Guard 5 pass both: slot, timer set, retry list, register/back, overlay."""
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
check("version 55/6.4", "versionCode = 55" in gradle and 'versionName = "6.4"' in gradle)
check("workflow vc55 controls", "ceir_vc55_controls.py" in workflow and "ceir_vc54_controls" not in workflow)
# NEW 1 bg match (vc54 color lesson)
check("NEW bg match app exact", "#0F172A" not in provider and '"#0A0A0B"' in provider and '"#F4F7FD"' in provider and "__BG__" in provider and "0xB3000000" not in provider and "overlay.setBackgroundColor(0x00000000)" in provider)
# NEW 2 one text only
check("NEW one text count1", provider.count("Verify you are human — checkbox ပေါ်ရင် နှိပ်ပါ")==1 and "font-size:15px" in provider and "margin-top:10px" in provider)
# NEW 3 no top title / no Burmese status / no token status change
check("NEW no title no status", "val title" not in provider and "လုံခြုံရေး စစ်ဆေးနေပါသည်" not in provider and "အတည်ပြုပြီးပါပြီ" not in provider)
# NEW 4 light contrast
check("NEW light contrast", '"#FFC400"' in provider and '"#B8860B"' in provider and "__TEXT__" in provider)
# NEW 5 mockup: theme follow, scrollbar off, wv bg, no padding, error panel kept hidden
check("NEW mockup theme scrollbar", 'if (req.dark) "dark" else "light"' in provider and "isVerticalScrollBarEnabled = false" in provider and "isHorizontalScrollBarEnabled = false" in provider and "wv.setBackgroundColor" in provider and "padding:12px" not in provider and "turnstile-error-panel" in provider and "display:none;margin-top:10px" in provider)
# GUARD 1 slot (vc47)
check("GUARD 4 slots status", content.count('<div id="cxr-ts-slot">')==4 and "function tsSlotStatus" in content and content.count("tsSlotStatus(")>=5)
# GUARD 2 timer set (vc51)
check("GUARD timer set all", "600_000" in main and "}, 120000);" in provider and "attempts > 480" in provider and "270_000" in provider)
# GUARD 3 retry list (vc52)
check("GUARD retry list all", all(x in provider for x in ['"110600"','"110620"','"200500"','"timeout"','"api-not-ready"','"render-gone"']) and 'startsWith("300")' in provider and 'startsWith("600")' in provider)
# GUARD 4 register/back (vc52)
check("GUARD register no-resend + back mint", "register uncertain no-resend" in content and "mintingCount.incrementAndGet()" in main and "စစ်နေတုန်း — ခဏစောင့်" in main)
# GUARD 5 overlay (vc53)
check("GUARD overlay opaque before api", "turnstile-app-overlay" in provider and "width:100vw;height:100vh" in provider and "z-index:2147483647" in provider and "overflow:hidden" in provider and "existingOverlay.remove()" in provider and provider.index("document.body.appendChild(overlay)") < provider.index("api.js?render=explicit") and "turnstile.render('#turnstile-widget-target'" in provider and "turnstile-widget-target" in provider)
# kept form
check("6s dialog only", provider.count("TurnstileBridge.onInteractive()")==1 and "}, 6000);" in provider and "before-interactive-callback" not in provider)
check("appearance execution dex", "isDeviceData ? 'interaction-only' : 'always'" in provider and "isDeviceData ? 'execute' : 'render'" in provider and "turnstile.execute(ourWidgetId)" in provider and "}, 300)" not in provider)
check("url check guards", "currentUrl.startsWith('https://ceir.gov.mm')" in provider and "_turnstileInjectedForAction === ACTION" in provider and "_turnstileRenderedForAction === ACTION" in provider)
check("error expired exact", "errorPanel.style.display = 'block';" in provider and "'Turnstile error ' + codeStr + ' — widget failed'" in provider and "turnstile.reset('#turnstile-widget-target')" in provider)
check("no holder no poll", "holder" not in provider and "getResponse" not in provider)
check("diagnostic cap crash fallback log", "msg.length > 2000" in provider and "panel auto-recover" in main and content.count("vc51 device-data fallback")==2 and "logLines.size > 1000" in main)
check("COPY IMEIs exact", '"COPY IMEIs"' in adapter and "COPY IMEIS" not in adapter and 'android:textAllCaps="false"' in layout)
check("altchaData dex webview kept", "altchaData=" in content and all(x in provider for x in ["CHECK_STATUS_URL","alpha = 0.01f","MIXED_CONTENT_NEVER_ALLOW"]))
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
