package com.myokooo.ceir.data

/**
 * vc37 — History dedupe (phone 2026-12-24):
 * - same IMEI set + same result  -> keep existing row, no duplicate, date kept
 * - same IMEI + result changed   -> update existing row, date = now (moves top)
 * - partial overlap 1 vs 2 IMEI  -> merge into one row: {A} then {A,B} expands
 *   the {A} row to {A,B}; {A,B} then {A} updates A only, B is kept.
 *   {A,C} vs {A,B} (neither a subset of the other) is NOT merged.
 * - existing duplicates on load  -> dedupe keeping the newest row, filling any
 *   missing IMEI/result from the older duplicate, older row deleted.
 * Sort stays scannedAt DESC (ScanDao.getAll), so an updated row is on top.
 */
object HistoryDedupe {

    data class Result(val status: String?, val tax: String?, val blocking: String?)

    data class DedupeOutcome(
        val kept: List<ScanEntity>,
        val deleteIds: List<String>,
        val updated: List<ScanEntity>
    )

    private fun norm(v: String?): String? = v?.trim()?.takeIf { it.isNotEmpty() }

    fun imeiSet(e: ScanEntity): Set<String> =
        setOfNotNull(norm(e.imei1), norm(e.imei2))

    fun resultMap(e: ScanEntity): Map<String, Result> {
        val out = LinkedHashMap<String, Result>()
        norm(e.imei1)?.let {
            out[it] = Result(norm(e.imei1Status), norm(e.imei1TaxPayment), norm(e.imei1BlockingStatus))
        }
        norm(e.imei2)?.let {
            out[it] = Result(norm(e.imei2Status), norm(e.imei2TaxPayment), norm(e.imei2BlockingStatus))
        }
        return out
    }

    /** True when one IMEI set contains the other (exact, subset or superset). */
    fun isSubsetPair(a: Set<String>, b: Set<String>): Boolean =
        a.isNotEmpty() && b.isNotEmpty() && (a.containsAll(b) || b.containsAll(a))

    /**
     * Best existing row for an incoming check/import row: exact set first,
     * then superset, then subset; newest first inside each rank.
     */
    fun findMatch(existing: List<ScanEntity>, incoming: ScanEntity): ScanEntity? {
        val inc = imeiSet(incoming)
        if (inc.isEmpty()) return null
        return existing
            .filter { isSubsetPair(imeiSet(it), inc) }
            .sortedWith(
                compareBy<ScanEntity> {
                    val s = imeiSet(it)
                    when {
                        s == inc -> 0
                        s.containsAll(inc) -> 1
                        else -> 2
                    }
                }.thenByDescending { it.scannedAt }
            )
            .firstOrNull()
    }

    private fun withResults(
        base: ScanEntity,
        imei1: String,
        imei2: String?,
        results: Map<String, Result>
    ): ScanEntity {
        val r1 = results[imei1]
        val r2 = imei2?.let { results[it] }
        return base.copy(
            imei1 = imei1,
            imei2 = imei2,
            imei1Status = r1?.status,
            imei1TaxPayment = r1?.tax,
            imei1BlockingStatus = r1?.blocking,
            imei2Status = r2?.status,
            imei2TaxPayment = r2?.tax,
            imei2BlockingStatus = r2?.blocking
        )
    }

    /**
     * Merge an incoming checked/imported row into its matched existing row.
     * Returns null when nothing changed (same set + same results) — caller
     * must then keep the existing row untouched (no duplicate, date kept).
     * Otherwise returns the updated existing row with scannedAt = now.
     */
    fun merge(existing: ScanEntity, incoming: ScanEntity, now: Long): ScanEntity? {
        val exSet = imeiSet(existing)
        val incSet = imeiSet(incoming)
        if (!isSubsetPair(exSet, incSet)) return null
        val exResults = resultMap(existing)
        val incResults = resultMap(incoming)
        val setExpanded = !exSet.containsAll(incSet)
        val resultChanged = incResults.any { (imei, r) -> exResults[imei] != r }
        // vc39 — ID-only change must not be dropped; blank incoming ID
        // never erases the stored ID, newest non-blank ID wins.
        val declarationIdChanged = norm(incoming.declarationId) != null &&
            norm(incoming.declarationId) != norm(existing.declarationId)
        if (!setExpanded && !resultChanged && !declarationIdChanged) return null

        val mergedResults = exResults + incResults
        val imei1 = norm(existing.imei1) ?: incSet.first()
        val imei2 = norm(existing.imei2)
            ?: incSet.firstOrNull { it != imei1 }
        return withResults(existing, imei1, imei2, mergedResults).copy(
            brand = norm(incoming.brand) ?: existing.brand,
            model = norm(incoming.model) ?: existing.model,
            manufacturer = norm(incoming.manufacturer) ?: existing.manufacturer,
            operatingSystem = norm(incoming.operatingSystem) ?: existing.operatingSystem,
            deviceType = norm(incoming.deviceType) ?: existing.deviceType,
            allocationDate = norm(incoming.allocationDate) ?: existing.allocationDate,
            declarationId = norm(incoming.declarationId) ?: existing.declarationId,
            scannedAt = now,
            syncStatus = 0,
            syncedAt = null
        )
    }

    /**
     * Scan-save merge: a scan carries no results, so it must never wipe a
     * checked row. Existing equal/superset row -> null (keep, date kept).
     * Existing subset {A} + scan {A,B} -> expand to {A,B}, A result kept.
     */
    fun mergeScan(
        existing: ScanEntity,
        imei1: String,
        imei2: String?,
        brand: String?,
        model: String?,
        now: Long
    ): ScanEntity? {
        val scanSet = setOfNotNull(norm(imei1), norm(imei2))
        val exSet = imeiSet(existing)
        if (!isSubsetPair(exSet, scanSet)) return null
        if (exSet.containsAll(scanSet)) return null
        val extra = scanSet.firstOrNull { it !in exSet } ?: return null
        return existing.copy(
            imei2 = norm(existing.imei2) ?: extra,
            brand = existing.brand?.takeIf { it.isNotBlank() } ?: brand,
            model = existing.model?.takeIf { it.isNotBlank() } ?: model,
            scannedAt = now,
            syncStatus = 0,
            syncedAt = null
        )
    }

    /**
     * Dedupe rows already on the phone (load time). Newest row wins; an older
     * duplicate whose IMEI set unions into the kept row (union size <= 2) is
     * folded in — missing IMEI/result filled from the older row — and deleted.
     * Kept list is newest-first (date sort).
     */
    fun dedupeExisting(rows: List<ScanEntity>): DedupeOutcome {
        val sorted = rows.sortedByDescending { it.scannedAt }
        val kept = mutableListOf<ScanEntity>()
        val deleteIds = mutableListOf<String>()
        val updated = mutableListOf<ScanEntity>()
        for (row in sorted) {
            val rowSet = imeiSet(row)
            val idx = kept.indexOfFirst { k ->
                val kSet = imeiSet(k)
                rowSet.isNotEmpty() && kSet.intersect(rowSet).isNotEmpty() &&
                    (kSet + rowSet).size <= 2
            }
            if (idx < 0) {
                kept.add(row)
                continue
            }
            val winner = kept[idx]
            val winnerSet = imeiSet(winner)
            val mergedResults = resultMap(row) + resultMap(winner)
            val imei1 = norm(winner.imei1) ?: rowSet.first()
            val imei2 = norm(winner.imei2) ?: rowSet.firstOrNull { it != imei1 }
            val folded = withResults(winner, imei1, imei2, mergedResults).copy(
                brand = winner.brand?.takeIf { it.isNotBlank() } ?: row.brand,
                model = winner.model?.takeIf { it.isNotBlank() } ?: row.model,
                // vc39 — newest row's ID wins; blank winner fills from older.
                declarationId = norm(winner.declarationId) ?: norm(row.declarationId)
            )
            if (folded != winner) {
                kept[idx] = folded
                updated.removeAll { it.id == folded.id }
                updated.add(folded)
            }
            deleteIds.add(row.id)
        }
        return DedupeOutcome(
            kept = kept.sortedByDescending { it.scannedAt },
            deleteIds = deleteIds,
            updated = updated
        )
    }
}
