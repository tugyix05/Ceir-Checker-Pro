#!/usr/bin/env python3
"""vc39 History ID controls. Fail vc38 / pass vc39."""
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
check("version 39/4.8", "versionCode = 39" in gradle and 'versionName = "4.8"' in gradle)
check("workflow vc39 controls, no vc38 pin", "ceir_vc39_controls.py" in workflow and "ceir_vc38_controls.py" not in workflow)
check("workflow unit tests", "testDebugUnitTest" in workflow)
print(f"\n{len(fails)} FAIL" if fails else "\nALL PASS")
sys.exit(1 if fails else 0)
