#!/usr/bin/env python3
"""vc53: dex dialog+visible widget all slots, retry all codes, crash auto-recover,
back mint guard, register no-resend. Lessons: vc40 casing, vc47 widget lost,
vc51 timer, vc52 narrow retry. Fail vc52 / pass vc53."""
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
check("version 53/6.2", "versionCode = 53" in gradle and 'versionName = "6.2"' in gradle)
check("workflow vc53 controls", "ceir_vc53_controls.py" in workflow and "ceir_vc52_controls" not in workflow)
# 1 dialog visible widget + checkbox (phone 21:25 all show)
check("dialog overlay same mint WebView", "fun showInteractive" in provider and "req.overlay = overlay" in provider and "wv.alpha = 1f" in provider and "wv.translationX = 0f" in provider)
check("dialog title checkbox tap", "checkbox ပေါ်ရင် နှိပ်ပါ" in provider)
check("widget shown at render never offscreen-only", "widget အကုန်ပြ" in provider and provider.count("TurnstileBridge.onInteractive()")>=3)
check("before-interactive shows dialog", "before-interactive-callback" in provider and "required: true" in provider)
check("6s interactive check backup", "t_interactive_check" in provider and "}, 6000);" in provider)
check("dialog dismissed finish+retry", provider.count("hideInteractive(req)")>=2)
check("dialog no double mint", "dialogShown" in provider and "No second mint" in provider)
# 2 slots 4 visible status
check("4 slots present", content.count('<div id="cxr-ts-slot">')==4)
check("slot status helper all slots", "function tsSlotStatus" in content and "querySelectorAll('[id=\"cxr-ts-slot\"]')" in content)
check("ensureWidgetSlot not noop", "tsSlotStatus('solving', action);" in content)
check("loading slot status", "tsSlotStatus('solving', 'verify-device')" in content)
check("mint start/ok/err slot status", content.count("tsSlotStatus(")>=5)
# 3 retry all codes
check("retryable set exact", all(x in provider for x in ['"110600"','"110620"','"200500"','"timeout"','"api-not-ready"','"render-gone"']))
check("retryable 300/600 families", 'startsWith("300")' in provider and 'startsWith("600")' in provider)
check("retry uses isRetryable once", "req.attempt == 0 && isRetryable(error)" in provider)
check("120s window kept", "}, 120000);" in provider and "polls > 480" in provider)
# 4 crash auto-recovery
check("panel auto-recover max2", "panel auto-recover" in main and "panelRecoverCount < 2" in main and "panelRecoverCount + 1" in main)
check("panel recover resumes same imeis", main.count('putExtra("imei1", pendingImei1)')>=2)
check("mint render-gone retryable", '"render-gone"' in provider)
# 5 back mint guard
check("mintingCount inc/dec", "mintingCount.incrementAndGet()" in main and "mintingCount.updateAndGet" in main)
back=main.split("fun onBackPressed")[1] if "fun onBackPressed" in main else ""
check("back guard mint+toast", "mintingCount.get() > 0" in back and "စစ်နေတုန်း — ခဏစောင့်" in back)
# 6 register no-resend
check("register uncertain no-resend", "register uncertain no-resend" in content and "/RegistrationRequest/.test(path)" in content)
check("register guard before fetch retry", "register uncertain no-resend" in content and "fetch fail/timeout, fresh-token retry once" in content and content.index("register uncertain no-resend") < content.index("fetch fail/timeout, fresh-token retry once"))
# lessons / good logic
check("COPY IMEIs exact + textAllCaps false", '"COPY IMEIs"' in adapter and "COPY IMEIS" not in adapter and 'android:textAllCaps="false"' in layout)
check("native timer 600s kept", "600_000" in main)
check("log cap 1000 + restored kept", "logLines.size > 1000" in main and "onRestoredLogs" in main)
check("device-data fallback kept", content.count("vc51 device-data fallback")==2)
check("dex features kept", all(x in provider for x in ["CHECK_STATUS_URL","320","alpha = 0.01f","MIXED_CONTENT_NEVER_ALLOW","api.js?render=explicit"]))
check("altchaData kept", "altchaData=" in content)
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
