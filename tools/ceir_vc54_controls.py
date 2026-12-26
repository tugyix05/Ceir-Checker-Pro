#!/usr/bin/env python3
"""vc54 dex overlay exact + lesson controls 10. Fail vc53 / pass vc54.
Lessons: vc40 rendered, vc47 slot lost, vc48 diagnostic cap, vc51 timer set,
vc52 retry scope+double-send+back gap, vc53 overlay missing."""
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
check("version 54/6.3", "versionCode = 54" in gradle and 'versionName = "6.3"' in gradle)
check("workflow vc54 controls", "ceir_vc54_controls.py" in workflow and "ceir_vc53_controls" not in workflow)
# 1 overlay exact rendered strings (vc40 lesson)
check("overlay id+style exact", "turnstile-app-overlay" in provider and "background:#0F172A" in provider and "width:100vw;height:100vh" in provider and "z-index:2147483647" in provider and "overflow:hidden" in provider)
check("widget target exact", "turnstile-widget-target" in provider and "min-height:65px;display:flex;align-items:center;justify-content:center;" in provider)
check("status text exact", "လုံခြုံရေး စစ်ဆေးနေပါသည် (Cloudflare Turnstile)..." in provider and "turnstile-status-text" in provider)
check("error panel exact", "turnstile-error-panel" in provider and "display:none;margin-top:10px" in provider and "rgba(239,68,68,0.2)" in provider)
check("old overlay remove", "existingOverlay.remove()" in provider)
check("append order", "overlay.appendChild(widgetBox)" in provider and provider.index("overlay.appendChild(widgetBox)") < provider.index("overlay.appendChild(statusText)") < provider.index("overlay.appendChild(errorPanel)") < provider.index("document.body.appendChild(overlay)"))
# 2 overlay before api.js wait
check("overlay before api wait", "document.body.appendChild(overlay)" in provider and provider.index("document.body.appendChild(overlay)") < provider.index("api.js?render=explicit"))
# 3 render selector, no transparent holder
check("render selector", "turnstile.render('#turnstile-widget-target'" in provider)
check("no holder left", "holder" not in provider and "data-ext-widget" not in provider)
# 4 both actions + immediate execute
check("appearance execution dex", "isDeviceData ? 'interaction-only' : 'always'" in provider and "isDeviceData ? 'execute' : 'render'" in provider)
check("execute immediate no 300ms", "turnstile.execute(ourWidgetId)" in provider and "}, 300)" not in provider)
# 5 checkbox 6s dialog only
check("6s dialog only", provider.count("TurnstileBridge.onInteractive()")==1 and "}, 6000);" in provider)
check("no before/after interactive", "before-interactive-callback" not in provider and "after-interactive-callback" not in provider)
check("dialog widget checkbox title", "fun showInteractive" in provider and "checkbox ပေါ်ရင် နှိပ်ပါ" in provider and "wv.alpha = 1f" in provider)
# 6 URL check + guards action string
check("url check", "currentUrl.startsWith('https://ceir.gov.mm')" in provider and "_turnstileInjectedForAction = null" in provider)
check("guards action string", "_turnstileInjectedForAction === ACTION" in provider and "_turnstileRenderedForAction === ACTION" in provider)
# 7 token/error/expired dex form
check("token status exact", "statusText.innerText = 'အတည်ပြုပြီးပါပြီ။';" in provider)
check("error panel show exact", "errorPanel.style.display = 'block';" in provider and "'Turnstile error ' + codeStr + ' — widget failed'" in provider)
check("expired reset selector", "turnstile.reset('#turnstile-widget-target')" in provider)
# 8 no poll/delay leftovers
check("no getResponse poll", "getResponse" not in provider)
# 9 kept phone decisions + lessons
check("4 slots status (vc47)", content.count('<div id="cxr-ts-slot">')==4 and "function tsSlotStatus" in content and content.count("tsSlotStatus(")>=5)
check("retry list all (vc52)", all(x in provider for x in ['"110600"','"110620"','"200500"','"timeout"','"api-not-ready"','"render-gone"']) and 'startsWith("300")' in provider and 'startsWith("600")' in provider)
check("timer set all (vc51)", "600_000" in main and "}, 120000);" in provider and "attempts > 480" in provider and "270_000" in provider)
check("register no-resend + back mint (vc52)", "register uncertain no-resend" in content and "mintingCount.incrementAndGet()" in main and "စစ်နေတုန်း — ခဏစောင့်" in main)
check("diagnostic cap (vc48)", "msg.length > 2000" in provider)
check("crash recovery kept", "panel auto-recover" in main and "panelRecoverCount < 2" in main)
check("device-data fallback kept", content.count("vc51 device-data fallback")==2)
check("log 1000 restored kept", "logLines.size > 1000" in main and "onRestoredLogs" in main)
# 10 good logic
check("COPY IMEIs exact (vc40)", '"COPY IMEIs"' in adapter and "COPY IMEIS" not in adapter and 'android:textAllCaps="false"' in layout)
check("altchaData kept", "altchaData=" in content)
check("dex webview kept", all(x in provider for x in ["CHECK_STATUS_URL","alpha = 0.01f","MIXED_CONTENT_NEVER_ALLOW"]))
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
