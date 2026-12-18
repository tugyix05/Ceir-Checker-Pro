#!/usr/bin/env python3
"""CEIR Tax planted controls. Each planted bad case must FAIL the
locked rule; the real rule must PASS. Exit 1 if any control passes
when it must fail, or fails when it must pass."""
import json, pathlib, sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
fails = []

def check(name, condition):
    print(("PASS " if condition else "FAIL ") + name)
    if not condition:
        fails.append(name)

def rhu(n, d):
    return (2 * n + d) // (2 * d)

def breakdown(tta):
    cd, ct, rf = rhu(tta * 20, 141), rhu(tta * 21, 141), rhu(tta * 100, 141)
    adj = tta - (cd + ct + rf)
    if adj < -1 or adj > 1 or rf + adj < 0:
        return None
    return rhu(tta * 400, 141), cd, ct, rf + adj, cd + ct

# Arithmetic anchors + sweep
check("anchor Redmi 15", breakdown(111038) == (315001, 15750, 16538, 78750, 32288))
check("anchor Redmi 15C", breakdown(88090) == (249901, 12495, 13120, 62475, 25615))
check("anchor Redmi Note 11R 5G", breakdown(114739) == (325501, 16275, 17089, 81375, 33364))
check("tta 0/1/2", [breakdown(t)[3] for t in (0, 1, 2)] == [0, 1, 2])
counts = {-1: 0, 0: 0, 1: 0}
ok = True
for tta in range(0, 2000001):
    b = breakdown(tta)
    if b is None or b[1] + b[2] + b[3] != tta:
        ok = False; break
    counts[tta - (rhu(tta*20,141) + rhu(tta*21,141) + rhu(tta*100,141))] += 1
check("sweep exact sum 0..2000000", ok)
check("sweep adjustment counts", counts == {-1: 312058, 0: 1375886, 1: 312057})

def key(b, m):
    return b.strip().lower() + "|" + m.strip().lower()

def merge(cache, payload):
    by_key = {}
    for r in payload:
        by_key.setdefault(key(r[0], r[1]), []).append(r)
    cache_keys = {key(r[0], r[1]) for r in cache}
    out, emitted = [], set()
    for r in cache:
        k = key(r[0], r[1])
        if k in by_key:
            if k not in emitted:
                emitted.add(k); out += by_key[k]
        else:
            out.append(r)
    out += [r for r in payload if key(r[0], r[1]) not in cache_keys]
    if len({key(r[0], r[1]) for r in out}) < len(cache_keys):
        return None
    return out

cache = [("Redmi", "Redmi 15", 111038), ("Vivo", "Vivo X200 FE", None),
         ("Xiaomi", "Civi 3", 259088), ("Xiaomi", "Civi 3", 310905)]
# blank -> filled replaces, one row only
m = merge(cache, [("Vivo", "Vivo X200 FE", 500000)])
check("blank-to-filled one row", [r for r in m if r[1] == "Vivo X200 FE"] == [("Vivo", "Vivo X200 FE", 500000)])
# filled -> blank replaces as it comes (planted keep-filled must fail)
m = merge(cache, [("Redmi", "Redmi 15", None)])
check("filled-to-blank as it comes", [r for r in m if r[1] == "Redmi 15"] == [("Redmi", "Redmi 15", None)])
# missing model kept (planted drop must fail)
check("missing model kept", any(r[1] == "Redmi 15" for r in merge(cache, [("New", "Phone 1", 1000)])))
# payload duplicates stay
m = merge(cache, [("Xiaomi", "Civi 3", 259088), ("Xiaomi", "Civi 3", 310905)])
check("payload duplicates stay", len([r for r in m if r[1] == "Civi 3"]) == 2)
# variant shrink: payload rows only, model count unchanged
m = merge(cache, [("Xiaomi", "Civi 3", 259088)])
check("variant shrink payload only", len([r for r in m if r[1] == "Civi 3"]) == 1)
check("variant shrink model count same",
      len({key(r[0], r[1]) for r in m}) == len({key(r[0], r[1]) for r in cache}))
# case/space replace, hyphen-vs-space different key
m = merge(cache, [(" redmi ", "REDMI 15", 111038)])
check("case/space replace one row", len([r for r in m if key(r[0], r[1]) == "redmi|redmi 15"]) == 1)
m = merge([("A", "X-1", 100)], [("A", "X 1", 200)])
check("hyphen-vs-space different key", len(m) == 2)

def parse(raw):
    s = (raw or "").strip()
    if not s:
        return None
    s = s.replace(",", "")
    if s.endswith("Ks"):
        s = s[:-2].strip()
    if not s.isdigit() or int(s) <= 0:
        return "INVALID"
    return int(s)

check("tax_raw 913300Ks", parse("913300Ks") == 913300)
check("tax_raw commas", parse("111,038") == 111038)
check("tax_raw garbage invalid", parse("12a3") == "INVALID")
check("tax_raw blank", parse("") is None)

# Source checks: dead button gone, Tax present, no source-error formula
content = (ROOT / "app/src/main/assets/content.js").read_text()
main = (ROOT / "app/src/main/java/com/myokooo/ceir/MainActivity.kt").read_text()
tax = (ROOT / "app/src/main/java/com/myokooo/ceir/TaxActivity.kt").read_text()
layout = (ROOT / "app/src/main/res/layout/activity_scanner.xml").read_text()
check("dead exportJpg gone content.js", "exportJpg" not in content and "__cxr_export" not in content)
check("dead Export JPG gone result path", "Export JPG" not in content)
check("dead bridge gone MainActivity", "exportJpg" not in main and "exportWebViewToJpg" not in main)
check("Back kept", "__cxr_back" in content)
check("Tax button in layout", "@+id/taxBtn" in layout)
check("equal weights bottom row", layout.count('android:layout_weight="1"') >= 3)
check("CT corrected formula", "CT = 5% of (BP + CD)" in tax)
check("CT source error absent", "CT = (5% of BP) + CD" not in tax)
check("blank 0 display", "0 ကျပ် (Ks)" in tax and "(သုညကျပ်)" in tax)
check("missing count wording", "Model အရေအတွက် မသိရသေး" in tax)
check("MediaStore route", "MediaStore.Downloads" in tax and "IS_PENDING" in tax)
check("no purple", "purple" not in tax.lower() and "#800080" not in tax)


# Phone field fix 2026-12-18: empty query = recent searches only,
# never the full device list. Planted old behaviour must FAIL.
check("empty query not full list", "if (q.isEmpty()) rows" not in tax)
check("empty query recents only", "recents.mapNotNull" in tax)
check("recent heading plain", '"Recent searches"' in tax)
check("recents persisted", "tax_recents.json" in tax)
check("recents cap 20", "RECENTS_CAP = 20" in tax)
check("typing filter matches only", ".contains(q)" in tax)

def add_recent(recents, brand, model, tax_ks, cap=20):
    k = (key(brand, model), tax_ks)
    return ([(brand, model, tax_ks)] +
            [r for r in recents if (key(r[0], r[1]), r[2]) != k])[:cap]

rec = []
for b, m, tx in [("Redmi", "Redmi 15", 111038), ("Vivo", "Vivo X200 FE", None),
                 (" redmi ", "REDMI 15", 111038)]:
    rec = add_recent(rec, b, m, tx)
check("recents newest first dedupe", [(key(b, m), tx) for b, m, tx in rec] ==
      [("redmi|redmi 15", 111038), ("vivo|vivo x200 fe", None)])
# duplicate keys: both amounts stay, exact row reopens (planted
# Brand+Model-only dedupe must fail this)
rec = []
for tx in (259088, 310905, 259088):
    rec = add_recent(rec, "Xiaomi", "Xiaomi Civi 3", tx)
check("recents duplicate-key amounts both kept",
      [tx for _, _, tx in rec] == [259088, 310905])
rec = []
for i in range(25):
    rec = add_recent(rec, "Brand", f"Model {i}", 1000 + i)
check("recents cap enforced", len(rec) == 20 and rec[0][1] == "Model 24" and rec[-1][1] == "Model 5")
# empty-query shown = recents resolved exact, no recents = no device rows
all_rows = [("Redmi", "Redmi 15", 111038), ("Vivo", "Vivo X200 FE", None),
            ("Xiaomi", "Xiaomi Civi 3", 259088), ("Xiaomi", "Xiaomi Civi 3", 310905)]
def shown_empty(recents, rows=all_rows):
    out = []
    for b, m, tx in recents:
        same = [r for r in rows if key(r[0], r[1]) == key(b, m)]
        exact = [r for r in same if r[2] == tx]
        if exact:
            out.append(exact[0])
        elif len(same) == 1:
            out.append(same[0])  # exact gone + unique: new amount
        # exact gone + 2+ rows: drop quietly, never guess
    return out
check("no recents no device rows", shown_empty([]) == [])
check("recents rows only", shown_empty([("Vivo", "Vivo X200 FE", None)]) == [all_rows[1]])
check("recent exact amount resolves",
      shown_empty([("Xiaomi", "Xiaomi Civi 3", 310905)]) == [all_rows[3]])
check("duplicate exact-gone dropped never guess", shown_empty([("Xiaomi", "Xiaomi Civi 3", 999)]) == [])
check("unique exact-gone shows new amount",
      shown_empty([("Redmi", "Redmi 15", 999)]) == [all_rows[0]])
check("gone model dropped", shown_empty([("No", "Such", 1)]) == [])

# Phone fix 4 source checks: planted Copy/Share/clock must FAIL
check("no Copy in Tax", "Copy" not in tax)
check("no Share in Tax", "Share" not in tax)
check("no Guide/Settings nav in Tax", "CEIR Guide" not in tax and "Feedback" not in tax)
check("Details button only card", '"ⓘ Details"' in tax)
check("found banner", "ရှာဖွေသည့်မော်ဒယ် - တွေ့ရှိပါသည်" in tax)
check("airport CD+CT card", "Airport Custom Tax (PD Form)" in tax and '"CD + CT"' in tax)
check("breakdown rows", all(s in tax for s in
      ["Customs Duty (BP × 5%)", "Commercial Tax (5% of BP + CD)",
       "Redemption Fine (BP × 25%)", "Standard TTA (CD + CT + RF)"]))
check("clock icon gone layout", "🕘" not in layout and "🕐" not in layout)
check("history text only", 'android:text="History"' in layout)
check("recents identity tax_ks", "it.third == row.taxKs" in tax)

# Yellow LEFT border 5dp #FFC61A every Tax card, not search/buttons/
# tax-amount inner card. Audit function so planted mutations must FAIL.
def border_audit(src):
    bad = []
    if 'Color.parseColor("#FFC61A")' not in src: bad.append("colour")
    if "LinearLayout.LayoutParams(dp(5)" not in src: bad.append("unit-not-5dp")
    if "LayoutParams(5," in src or "width = 5" in src: bad.append("literal-px")
    # named cards: list, selected, breakdown, id, zero, tta, bp, air
    if src.count("taxCard(") < 9: bad.append("border-missing-card")
    if "val taxBox = innerCard()" not in src: bad.append("inner-card-bordered")
    if "background = card()" not in src: bad.append("search-bordered-or-missing")
    # breakdown rows separate cards: no bordered parent wrapping rows
    if "detailContent.addView(breakdownRow" not in src: bad.append("double-border-parent")
    return bad

check("border audit real source", border_audit(tax) == [])
check("planted border missing fails",
      border_audit(tax.replace("val (bpBox, bpInner) = taxCard()",
                               "val bpBox = innerCard(); val bpInner = bpBox")) != [])
check("planted wrong unit px fails",
      border_audit(tax.replace("LinearLayout.LayoutParams(dp(5)",
                               "LinearLayout.LayoutParams(5,")) != [])
check("planted wrong colour fails",
      border_audit(tax.replace("#FFC61A", "#FF0000")) != [])
check("planted border on inner tax card fails",
      border_audit(tax.replace("val taxBox = innerCard()",
                               "val (taxBox, _) = taxCard()")) != [])
check("planted doubled border fails",
      border_audit(tax.replace("detailContent.addView(breakdownRow",
                               "detailContent.addView(taxCard().first) # breakdownRow")) != [])
check("border not on buttons", "actionButton" in tax and
      "leftBorderBar" not in tax.split("private fun actionButton")[1].split("override fun onCreate")[0])
check("resolve exact-first source", "sameKey.firstOrNull { it.taxKs == taxKs }" in tax)
check("resolve unique-only source", "if (sameKey.size == 1) sameKey[0] else null" in tax)
check("details pinned outside scroll", "Details pinned outside the card scroll" in tax)
check("export in details sheet top", tax.index('"↓ Export JPG"') < tax.index("detailContent = LinearLayout"))

db = json.loads((ROOT / "app/src/main/assets/ceir-tax-db.json").read_text())
check("bundled rows 403", len(db["rows"]) == 403)

print("RESULT", "FAIL " + ",".join(fails) if fails else "ALL PASS")
sys.exit(1 if fails else 0)
