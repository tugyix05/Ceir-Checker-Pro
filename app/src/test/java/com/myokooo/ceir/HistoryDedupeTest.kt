package com.myokooo.ceir

import com.myokooo.ceir.data.HistoryDedupe
import com.myokooo.ceir.data.ScanEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc37 History dedupe controls — real logic, run in CI (testDebugUnitTest). */
class HistoryDedupeTest {

    private val a = "111111111111111"
    private val b = "222222222222222"
    private val c = "333333333333333"

    private fun row(
        id: String,
        imei1: String,
        imei2: String? = null,
        tax1: String? = "PAID",
        tax2: String? = if (imei2 != null) "PAID" else null,
        at: Long = 1000L,
        declarationId: String? = null
    ) = ScanEntity(
        id = id, deviceId = "dev", imei1 = imei1, imei2 = imei2,
        imei1TaxPayment = tax1, imei2TaxPayment = tax2, scannedAt = at,
        declarationId = declarationId
    )

    @Test
    fun sameSetSameResult_noDuplicate_keepExisting() {
        val existing = row("old", a, b, at = 1000L)
        val incoming = row("new", a, b, at = 2000L)
        val match = HistoryDedupe.findMatch(listOf(existing), incoming)
        assertEquals("old", match?.id)
        // null merge = caller keeps existing untouched, date kept
        assertNull(HistoryDedupe.merge(existing, incoming, now = 2000L))
    }

    @Test
    fun sameSetReversedSameResult_noDuplicate() {
        val existing = row("old", a, b)
        val incoming = row("new", b, a)
        assertNull(HistoryDedupe.merge(existing, incoming, now = 2000L))
    }

    @Test
    fun sameSetResultChanged_updateExisting_movesTop() {
        val existing = row("old", a, b, tax2 = "UNPAID", at = 1000L)
        val incoming = row("new", a, b, tax2 = "PAID", at = 2000L)
        val merged = HistoryDedupe.merge(existing, incoming, now = 2000L)
        assertNotNull(merged)
        assertEquals("old", merged!!.id)
        assertEquals("PAID", merged.imei2TaxPayment)
        assertEquals(2000L, merged.scannedAt)
    }

    @Test
    fun partialOverlap_oneThenTwo_expandsSameRow() {
        // Phone screenshot case: {A} 1 IMEI row, later {A,B} 2 IMEIs.
        val existing = row("old", a, null, at = 1000L)
        val incoming = row("new", a, b, at = 2000L)
        val match = HistoryDedupe.findMatch(listOf(existing), incoming)
        assertEquals("old", match?.id)
        val merged = HistoryDedupe.merge(existing, incoming, now = 2000L)
        assertNotNull(merged)
        assertEquals("old", merged!!.id)
        assertEquals(a, merged.imei1)
        assertEquals(b, merged.imei2)
        assertEquals(2000L, merged.scannedAt)
    }

    @Test
    fun partialOverlap_twoThenOne_sameResult_keep() {
        val existing = row("old", a, b, at = 1000L)
        val incoming = row("new", a, null, at = 2000L)
        assertNull(HistoryDedupe.merge(existing, incoming, now = 2000L))
    }

    @Test
    fun partialOverlap_twoThenOne_resultChanged_updatesA_keepsB() {
        val existing = row("old", a, b, tax1 = "UNPAID", tax2 = "UNPAID", at = 1000L)
        val incoming = row("new", a, null, tax1 = "PAID", at = 2000L)
        val merged = HistoryDedupe.merge(existing, incoming, now = 2000L)
        assertNotNull(merged)
        assertEquals("PAID", merged!!.imei1TaxPayment)
        assertEquals("UNPAID", merged.imei2TaxPayment)
        assertEquals(b, merged.imei2)
        assertEquals(2000L, merged.scannedAt)
    }

    @Test
    fun sharedOneButNeitherSubset_notMerged() {
        // {A,C} vs {A,B}: named exact — not the same device pair, no merge.
        val existing = row("old", a, b)
        val incoming = row("new", a, c)
        assertNull(HistoryDedupe.findMatch(listOf(existing), incoming))
    }

    @Test
    fun scanSave_neverWipesCheckedRow() {
        val existing = row("old", a, b, at = 1000L)
        assertNull(HistoryDedupe.mergeScan(existing, a, b, "BRAND", "MODEL", now = 2000L))
        assertNull(HistoryDedupe.mergeScan(existing, a, null, "BRAND", "MODEL", now = 2000L))
    }

    @Test
    fun scanSave_subsetExpands_keepsResult() {
        val existing = row("old", a, null, at = 1000L)
        val merged = HistoryDedupe.mergeScan(existing, a, b, "BRAND", "MODEL", now = 2000L)
        assertNotNull(merged)
        assertEquals(b, merged!!.imei2)
        assertEquals("PAID", merged.imei1TaxPayment)
        assertEquals(2000L, merged.scannedAt)
    }

    @Test
    fun existingDuplicates_loadDedupe_keepsNewest_dateSorted() {
        val older = row("older", a, null, at = 1000L)
        val newer = row("newer", a, b, at = 2000L)
        val other = row("other", c, null, at = 1500L)
        val out = HistoryDedupe.dedupeExisting(listOf(older, other, newer))
        assertEquals(listOf("newer", "other"), out.kept.map { it.id })
        assertEquals(listOf("older"), out.deleteIds)
        // date sort: newest first
        assertTrue(out.kept.zipWithNext().all { (x, y) -> x.scannedAt >= y.scannedAt })
    }

    @Test
    fun existingDuplicates_newerSubset_foldsOlderSecondImei() {
        val older = row("older", a, b, tax2 = "UNPAID", at = 1000L)
        val newer = row("newer", a, null, at = 2000L)
        val out = HistoryDedupe.dedupeExisting(listOf(older, newer))
        assertEquals(1, out.kept.size)
        assertEquals("newer", out.kept[0].id)
        assertEquals(b, out.kept[0].imei2)
        assertEquals("UNPAID", out.kept[0].imei2TaxPayment)
        assertEquals(listOf("older"), out.deleteIds)
        assertEquals(1, out.updated.size)
    }

    @Test
    fun updatedRow_sortsToTop() {
        val x = row("x", a, b, tax1 = "UNPAID", at = 1000L)
        val y = row("y", c, null, at = 1500L)
        val merged = HistoryDedupe.merge(x, row("n", a, b, tax1 = "PAID"), now = 3000L)!!
        val sorted = listOf(y, merged).sortedByDescending { it.scannedAt }
        assertEquals("x", sorted[0].id)
    }

    @Test
    fun idOnlyChange_sameResult_updatesId_movesTop_syncReopened() {
        val existing = row("old", a, b, at = 1000L)
        val incoming = row("new", a, b, at = 2000L, declarationId = "MM-CR-1")
        val merged = HistoryDedupe.merge(existing, incoming, now = 2000L)
        assertNotNull(merged)
        assertEquals("MM-CR-1", merged!!.declarationId)
        assertEquals(2000L, merged.scannedAt)
        assertEquals(0, merged.syncStatus)
    }

    @Test
    fun blankIncomingId_neverErasesStoredId() {
        val existing = row("old", a, b, tax2 = "UNPAID", declarationId = "MM-CR-1")
        val incoming = row("new", a, b, tax2 = "PAID", declarationId = null)
        val merged = HistoryDedupe.merge(existing, incoming, now = 2000L)
        assertEquals("MM-CR-1", merged!!.declarationId)
    }

    @Test
    fun newestIdWins_onMerge() {
        val existing = row("old", a, b, declarationId = "MM-CR-OLD")
        val incoming = row("new", a, b, declarationId = "MM-CR-NEW")
        val merged = HistoryDedupe.merge(existing, incoming, now = 2000L)
        assertEquals("MM-CR-NEW", merged!!.declarationId)
    }

    @Test
    fun loadDedupe_winnerBlankId_fillsFromOlder() {
        val older = row("older", a, b, at = 1000L, declarationId = "MM-CR-1")
        val newer = row("newer", a, b, at = 2000L)
        val out = HistoryDedupe.dedupeExisting(listOf(older, newer))
        assertEquals(1, out.kept.size)
        assertEquals("MM-CR-1", out.kept[0].declarationId)
    }

    @Test
    fun loadDedupe_newestIdWins() {
        val older = row("older", a, b, at = 1000L, declarationId = "MM-CR-OLD")
        val newer = row("newer", a, b, at = 2000L, declarationId = "MM-CR-NEW")
        val out = HistoryDedupe.dedupeExisting(listOf(older, newer))
        assertEquals("MM-CR-NEW", out.kept[0].declarationId)
    }
}
