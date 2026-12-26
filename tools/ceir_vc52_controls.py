#!/usr/bin/env python3
"""vc52: timer stage-reset, fetch abort+fresh retry, restored log, back guard, render-gone x2, mint try/catch. Fail vc51 / pass vc52."""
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
workflow=read(".github/workflows/build.yml")
# version/workflow
check("version 52/6.1", "versionCode = 52" in gradle and 'versionName = "6.1"' in gradle)
check("workflow vc52 controls, no vc51 pin", "ceir_vc52_controls.py" in workflow and "ceir_vc51_controls" not in workflow)
# 1 timer
check("native timer 600s not 120s", "600_000" in main and "}, 120_000)" not in main)
check("timer reset fn removes old", "fun resetNativeTimeout()" in main and "removeCallbacks(it)" in main)
check("timer reset on progress+mint+checking", main.count("resetNativeTimeout()")>=5)
check("timer idle/result/error no fire", "!checkFinished" in main and "errorPanel.visibility != View.VISIBLE" in main)
check("errorPanel hidden on result", "errorPanel.visibility = View.GONE" in main.split("fun onResultReceived")[1].split("fun showNativeError")[0])
check("errorPanel hidden on progress", "progress after timeout hides error" in main)
check("timer cancel on result/error/destroy", main.count("cancelNativeTimeout()")>=4)
# 2 fetch abort + fresh retry
check("AbortController 60s", "new AbortController()" in content and "__ctl.abort()" in content and "}, 60000)" in content)
check("fetch signal wired", "signal: __ctl ? __ctl.signal : undefined" in content)
check("abort timer cleared", "clearTimeout(__abortT)" in content)
check("fetch timeout statusText", "'fetch timeout'" in content and "AbortError" in content)
check("verify fetch-fail fresh-token retry once", "verify fetch fail/timeout, fresh-token retry once" in content and "r.status === 0 && !fetchRetried" in content)
check("apiCall fetch-fail fresh-token retry once", "fetch fail/timeout, fresh-token retry once" in content and "res.status === 0 && !fetchRetried" in content)
check("retry flag prevents loop", "verifyAll(imeis, attemptNo, challengeRetried, true)" in content and "attempt(n + 1, challengeRetried, true)" in content)
check("success path kept", "t_verify_ok" in content and "return { status: r.status, ok: r.ok" in content)
# 3 restored log
check("boot reads saved logs to bridge cap1000", "Android.onRestoredLogs" in content and "__savedLogs.slice(-1000)" in content)
check("native restored bridge cap1000 merge", "fun onRestoredLogs" in main and "takeLast(1000)" in main and "restored logs n=" in main)
check("restored once guard", "restoredLogsImported" in main)
check("log cap 1000 kept", "logLines.size > 1000" in main)
# 4 back guard
back=main.split("fun onBackPressed")[1] if "fun onBackPressed" in main else ""
check("back guard toast wait", "စစ်နေတုန်း — ခဏစောင့်" in back and "Toast.LENGTH_SHORT" in back)
check("back guard busy condition", "checkingCount.get() > 0" in back and "loadingPanel.visibility == View.VISIBLE" in back and "!booted" in back)
check("back error/result normal", "errorPanel.visibility != View.VISIBLE" in back and "goBackToScanner()" in back)
check("checking bridge count", "fun onChecking" in main and "Android.onChecking(true)" in content and "Android.onChecking(false)" in content)
# 5 render gone x2
check("panel onRenderProcessGone true+destroy+retry error", main.count("onRenderProcessGone")==1 and "panel render-gone" in main and "view?.destroy()" in main)
check("mint onRenderProcessGone true+callback", provider.count("onRenderProcessGone")==1 and '"render-gone"' in provider and "return true" in provider.split("onRenderProcessGone")[1][:400])
check("RenderProcessGoneDetail imported x2", "import android.webkit.RenderProcessGoneDetail" in main and "import android.webkit.RenderProcessGoneDetail" in provider)
# 6 startAttempt try/catch
check("startAttempt try/catch error callback", "startAttemptInner(req)" in provider and '"webview-create-fail"' in provider and "catch (e: Exception)" in provider.split("fun startAttempt(")[1].split("fun startAttemptInner")[0])
check("mint create/add/load inside inner", all(x in provider for x in ["WebView(activity)","addView(wv)","loadUrl(CHECK_STATUS_URL)"]))
# good logic kept pins
check("vc51 token window 120s kept", "}, 120000);" in provider)
check("vc51 guard 570s kept", "}, 570000);" in content)
check("vc51 auto-retry kept", 'error == "300010" || error == "api-not-ready"' in provider)
check("device-data fallback kept", content.count("vc51 device-data fallback")==2)
adapter=read(B+"HistoryAdapter.kt")
check("COPY IMEIs exact casing", '"COPY IMEIs"' in adapter and "COPY IMEIS" not in adapter)
check("no white-on-yellow added", "color:#fff" not in content.split("vc52")[1] if "vc52" in content else False)
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
