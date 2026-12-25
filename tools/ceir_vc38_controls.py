#!/usr/bin/env python3
"""vc38 NEW completed + vc37 History dedupe wiring controls.

Real logic is proven by HistoryDedupeTest (CI testDebugUnitTest); these
controls prove the wiring: save/load/import/scan paths all use
HistoryDedupe, old exact-pair-only dedupe is gone from load, date sort
is scannedAt DESC, version pins vc38/4.7, ID NEW completed screen, vc36 COPY/placeholder fixes kept.

Usage: python3 tools/ceir_vc38_controls.py [repo_root]
"""
import pathlib
import sys

ROOT = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent.parent
fails = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + ((" :: " + detail) if detail and not ok else ""))
    if not ok:
        fails.append(name)


def read(p):
    f = ROOT / p
    return f.read_text() if f.exists() else ""


base = "app/src/main/java/com/myokooo/ceir/"
dedupe = read(base + "data/HistoryDedupe.kt")
dao = read(base + "data/ScanDao.kt")
main = read(base + "MainActivity.kt")
scanner = read(base + "ScannerActivity.kt")
history = read(base + "HistoryActivity.kt")
gradle = read("app/build.gradle.kts")
test = read("app/src/test/java/com/myokooo/ceir/HistoryDedupeTest.kt")
workflow = read(".github/workflows/build.yml")

check("HistoryDedupe exists", "object HistoryDedupe" in dedupe)
for fn in ["fun findMatch", "fun merge(", "fun mergeScan", "fun dedupeExisting", "fun isSubsetPair"]:
    check(f"HistoryDedupe {fn}", fn in dedupe)
check("same/same returns null (keep existing)",
      "if (!setExpanded && !resultChanged) return null" in dedupe)
check("changed sets scannedAt = now (moves top)", "scannedAt = now" in dedupe)
check("load dedupe newest first", "sortedByDescending { it.scannedAt }" in dedupe)

check("DAO getAll date sort DESC",
      'SELECT * FROM scans ORDER BY scannedAt DESC' in dao)
check("DAO getAllOnce", "suspend fun getAllOnce()" in dao)
check("DAO deleteByIds", "suspend fun deleteByIds" in dao)
check("DAO old deleteDuplicates gone", "deleteDuplicates" not in dao)

check("MainActivity save uses findMatch+merge",
      "HistoryDedupe.findMatch(dao.getAllOnce(), entity)" in main
      and "HistoryDedupe.merge(" in main)
check("MainActivity same/same no insert (merged null guard)",
      "if (merged != null) dao.insert(merged)" in main)
check("Scanner scan-save uses mergeScan (never wipes checked)",
      "HistoryDedupe.mergeScan(" in scanner)
check("History load dedupes existing, newest kept",
      "HistoryDedupe.dedupeExisting(dao.getAllOnce())" in history
      and "dao.deleteByIds(outcome.deleteIds)" in history)
check("History import uses findMatch+merge",
      "HistoryDedupe.findMatch(dao.getAllOnce(), incoming)" in history)
check("no findByImeiPair call sites left",
      "dao.findByImeiPair" not in main + scanner + history)

for case in ["sameSetSameResult_noDuplicate_keepExisting",
             "sameSetResultChanged_updateExisting_movesTop",
             "partialOverlap_oneThenTwo_expandsSameRow",
             "partialOverlap_twoThenOne_resultChanged_updatesA_keepsB",
             "sharedOneButNeitherSubset_notMerged",
             "existingDuplicates_loadDedupe_keepsNewest_dateSorted",
             "updatedRow_sortsToTop"]:
    check(f"unit test {case}", case in test)
check("junit testImplementation", 'testImplementation("junit:junit:' in gradle)
check("workflow runs unit tests", "testDebugUnitTest" in workflow)
check("workflow runs vc38 controls", "ceir_vc38_controls.py" in workflow)

check("versionCode 38", "versionCode = 38" in gradle)
check("versionName 4.7", 'versionName = "4.7"' in gradle)
# vc36 fixes must stay
check("vc36 COPY tint fix kept", "backgroundTintList = null" in scanner)
check("vc36 placeholder 12sp kept", "setTextSize" in scanner and "12f" in scanner)

# vc38: ID NEW -> portal completed screen, good logic untouched
content = read("app/src/main/assets/content.js")
check("NEW branch completed", "if (bs === 'NEW') return 'completed';" in content)
check("UNPAID pay kept", "if (bs === 'UNPAID') return 'pay';" in content)
check("PAID done kept", "if (bs === 'PAID') return 'paid';" in content)
check("completed renders renderDone", "branch === 'completed'" in content and "renderDone();" in content)
for t in ["Application completed", "Keep your Application ID: ",
          "Wait for your application to be approved by the responsible public officer. IMEIs will be register free of charge."]:
    check("completed text " + t[:30], t in content)

print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
