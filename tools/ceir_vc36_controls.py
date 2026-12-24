#!/usr/bin/env python3
"""vc36 static rendered-spec controls (NOT Robolectric/runtime proof).

Asserts the exact rendered-spec inputs for the two vc36 fixes:
1. COPY / COPY BOTH (x3): app:backgroundTint="@null" in layout AND
   (btn as? MaterialButton)?.backgroundTintList = null in code, so the
   MaterialButton tint cannot override bg_btn_copy_tint (#3A3005).
2. styleImeiBox empty box: autosize NONE + setTextSize SP 12f direct;
   digits branch keeps mono bold + uniform autosize; gravity CENTER.
3. Version pins vc36 / 4.5.

Usage: python3 tools/ceir_vc36_controls.py [repo_root]
Exit 0 = all pass, 1 = any fail (each failure printed).
"""
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent.parent
ANDROID = "{http://schemas.android.com/apk/res/android}"
APP = "{http://schemas.android.com/apk/res-auto}"
fails = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + ((" :: " + detail) if detail and not ok else ""))
    if not ok:
        fails.append(name)


layout_path = ROOT / "app/src/main/res/layout/activity_scanner.xml"
code_path = ROOT / "app/src/main/java/com/myokooo/ceir/ScannerActivity.kt"
gradle_path = ROOT / "app/build.gradle.kts"
layout = layout_path.read_text()
code = code_path.read_text()
gradle = gradle_path.read_text()

# --- Fix 1 layout: xmlns:app + app:backgroundTint=@null on each COPY button
check("layout xmlns:app declared",
      'xmlns:app="http://schemas.android.com/apk/res-auto"' in layout)
check("layout app:backgroundTint=@null count == 3",
      layout.count('app:backgroundTint="@null"') == 3,
      f"count={layout.count(chr(34)) and layout.count('app:backgroundTint=')}")
root_el = ET.parse(layout_path).getroot()
by_id = {el.get(ANDROID + "id"): el for el in root_el.iter() if el.get(ANDROID + "id")}
for btn_id, text in [("@+id/copyBothBtn", "COPY BOTH"),
                     ("@+id/copyImei1Btn", "COPY"),
                     ("@+id/copyImei2Btn", "COPY")]:
    el = by_id.get(btn_id)
    check(f"{btn_id} exists", el is not None)
    if el is None:
        continue
    check(f"{btn_id} text == {text}", el.get(ANDROID + "text") == text,
          repr(el.get(ANDROID + "text")))
    check(f"{btn_id} app:backgroundTint == @null",
          el.get(APP + "backgroundTint") == "@null",
          repr(el.get(APP + "backgroundTint")))
    check(f"{btn_id} background == bg_btn_copy_tint (#3A3005 drawable)",
          el.get(ANDROID + "background") == "@drawable/bg_btn_copy_tint",
          repr(el.get(ANDROID + "background")))

# --- Fix 1 code: import + backgroundTintList = null for all three
check("code imports MaterialButton",
      "import com.google.android.material.button.MaterialButton" in code)
check("material dependency present (import resolves)",
      "com.google.android.material:material:" in gradle)
for var in ["copyBothBtn", "copyImei1Btn", "copyImei2Btn"]:
    pat = rf"\({var} as\? MaterialButton\)\?\.backgroundTintList = null"
    check(f"code ({var} as? MaterialButton)?.backgroundTintList = null x1",
          len(re.findall(pat, code)) == 1,
          f"count={len(re.findall(pat, code))}")

# --- Fix 2 styleImeiBox
m = re.search(r"private fun styleImeiBox\(box: EditText\) \{(.*?)\n    \}\n", code, re.S)
check("styleImeiBox found", m is not None)
body = m.group(1) if m else ""
check("styleImeiBox gravity CENTER (placeholder + digits)", "box.gravity = Gravity.CENTER" in body)
empty_m = re.search(r"if \(box\.text\.isEmpty\(\)\) \{(.*?)\} else \{", body, re.S)
digits_m = re.search(r"\} else \{(.*)\}\s*$", body, re.S)
empty = empty_m.group(1) if empty_m else ""
digits = digits_m.group(1) if digits_m else ""
check("empty branch found", bool(empty))
check("empty: autosize NONE",
      "box.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)" in empty)
check("empty: setTextSize SP 12f direct",
      "box.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)" in empty)
check("empty: NONE before setTextSize (order)",
      0 <= empty.find("AUTO_SIZE_TEXT_TYPE_NONE") < empty.find("setTextSize"))
check("empty: no uniform autosize left",
      "setAutoSizeTextTypeUniformWithConfiguration" not in empty)
check("empty: typeface DEFAULT (hint)", "box.typeface = Typeface.DEFAULT" in empty)
check("digits branch found", bool(digits))
check("digits: mono bold",
      "Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)" in digits)
check("digits: uniform autosize kept (8..14 base, density-scaled)",
      "setAutoSizeTextTypeUniformWithConfiguration" in digits
      and "(14 * f)" in digits and "minOf(8," in digits)

# --- Version pins
check("versionCode == 36", re.search(r"versionCode = 36\b", gradle) is not None)
check('versionName == "4.5"', 'versionName = "4.5"' in gradle)
check("no stale versionCode 35 / 4.4 pin",
      "versionCode = 35" not in gradle and 'versionName = "4.4"' not in gradle)

print(f"\n{'ALL PASS' if not fails else 'FAILURES: ' + ', '.join(fails)} ({len(fails)} failed)")
sys.exit(1 if fails else 0)
