package com.myokooo.ceir

import java.util.Locale

data class TaxRow(val brand: String, val model: String, val taxKs: Long?) {
    val key: String get() = TaxLogic.key(brand, model)
}

data class TaxBreakdown(
    val bp: Long, val cd: Long, val ct: Long, val rf: Long,
    val tta: Long, val airport: Long, val adjustment: Long
)

sealed class TaxParse {
    object Blank : TaxParse()
    data class Value(val amount: Long) : TaxParse()
    object Invalid : TaxParse()
}

object TaxLogic {
    fun key(brand: String, model: String): String =
        brand.trim().lowercase(Locale.ROOT) + "|" + model.trim().lowercase(Locale.ROOT)

    // Parse: any currency letters/symbols as prefix and/or suffix
    // (Ks, MMK, $, ...), commas/spaces in amount; digits exact.
    // Decimal, negative, or letters inside the amount stay Invalid.
    fun parseTaxRaw(raw: String?): TaxParse {
        if (raw == null) return TaxParse.Blank
        val s = raw.trim().replace(",", "")
        if (s.isEmpty()) return TaxParse.Blank
        val m = Regex("""^[^\d\-+.]*?(\d(?:[\d ]*\d)?)[^\d\-+.]*$""").matchEntire(s)
            ?: return TaxParse.Invalid
        val digits = m.groupValues[1].replace(" ", "")
        val v = digits.toLongOrNull() ?: return TaxParse.Invalid
        if (v <= 0) return TaxParse.Invalid
        return TaxParse.Value(v)
    }

    private fun roundHalfUp(numerator: Long, denominator: Long): Long =
        (2 * numerator + denominator) / (2 * denominator)

    // Exact sum: CD 20/141, CT 21/141, RF 100/141 of TTA, RF absorbs -1/0/+1.
    fun breakdown(tta: Long): TaxBreakdown? {
        if (tta < 0) return null
        val cd = roundHalfUp(tta * 20, 141)
        val ct = roundHalfUp(tta * 21, 141)
        val rf = roundHalfUp(tta * 100, 141)
        val adj = tta - (cd + ct + rf)
        if (adj < -1 || adj > 1) return null
        val rfAdj = rf + adj
        if (rfAdj < 0) return null
        val bp = roundHalfUp(tta * 400, 141)
        return TaxBreakdown(bp, cd, ct, rfAdj, tta, cd + ct, adj)
    }

    data class CleanResult(val rows: List<TaxRow>, val error: String?)

    // rawRows: Triple(brand, model, taxRaw). Empty rows dropped first,
    // exact duplicates dropped, sanity bounds locked in deal.
    fun cleanAndCheck(rawRows: List<Triple<String, String, String>>): CleanResult {
        val nonEmpty = rawRows.filter {
            it.first.isNotBlank() || it.second.isNotBlank() || it.third.isNotBlank()
        }
        if (nonEmpty.isEmpty()) return CleanResult(emptyList(), "empty payload")
        var blankTax = 0
        var nonBlankTax = 0
        var parsedOk = 0
        val rows = mutableListOf<TaxRow>()
        for ((brand, model, taxRaw) in nonEmpty) {
            if (brand.isBlank() || model.isBlank()) {
                return CleanResult(emptyList(), "row missing brand/model")
            }
            when (val p = parseTaxRaw(taxRaw)) {
                is TaxParse.Blank -> { blankTax++; rows.add(TaxRow(brand.trim(), model.trim(), null)) }
                is TaxParse.Value -> { nonBlankTax++; parsedOk++; rows.add(TaxRow(brand.trim(), model.trim(), p.amount)) }
                is TaxParse.Invalid -> return CleanResult(emptyList(), "unparseable tax: $taxRaw")
            }
        }
        val distinct = rows.distinct()
        val dupCount = rows.size - distinct.size
        if (distinct.size < 100) return CleanResult(emptyList(), "cleaned count ${distinct.size} under 100")
        if (blankTax * 100 > nonEmpty.size * 2) return CleanResult(emptyList(), "blank tax rate over 2 percent")
        if (dupCount * 100 > nonEmpty.size * 5) return CleanResult(emptyList(), "duplicate rate over 5 percent")
        if (nonBlankTax > 0 && parsedOk * 100 < nonBlankTax * 99) {
            return CleanResult(emptyList(), "tax parse rate under 99 percent")
        }
        return CleanResult(distinct, null)
    }

    fun modelCount(rows: List<TaxRow>): Int = rows.map { it.key }.distinct().size

    // Merge: same key replaced by payload rows, absent key kept,
    // new key added. Returns null if merged model count would drop.
    fun merge(cache: List<TaxRow>, payload: List<TaxRow>): List<TaxRow>? {
        val payloadByKey = payload.groupBy { it.key }
        val cacheKeys = cache.map { it.key }.toSet()
        val out = mutableListOf<TaxRow>()
        val emitted = mutableSetOf<String>()
        for (row in cache) {
            if (row.key in payloadByKey) {
                if (emitted.add(row.key)) out.addAll(payloadByKey.getValue(row.key))
            } else {
                out.add(row)
            }
        }
        for (row in payload) {
            if (row.key !in cacheKeys) out.add(row)
        }
        if (modelCount(out) < modelCount(cache)) return null
        return out
    }

    private val digits = arrayOf("", "တစ်", "နှစ်", "သုံး", "လေး", "ငါး", "ခြောက်", "ခုနစ်", "ရှစ်", "ကိုး")

    fun burmeseWords(amount: Long): String {
        if (amount == 0L) return "သုညကျပ်"
        return words(amount) + "ကျပ်"
    }

    private fun words(n: Long): String {
        if (n == 0L) return ""
        if (n >= 100000) {
            val head = words(n / 100000)
            val rest = n % 100000
            return head + "သိန်း" + if (rest > 0) words(rest) else ""
        }
        val places = listOf(
            10000L to ("သောင်း" to "သောင်း"),
            1000L to ("ထောင်" to "ထောင့်"),
            100L to ("ရာ" to "ရာ့"),
            10L to ("ဆယ်" to "ဆယ့်")
        )
        for ((place, names) in places) {
            if (n >= place) {
                val d = (n / place).toInt()
                val rest = n % place
                val name = if (rest > 0) names.second else names.first
                return digits[d] + name + if (rest > 0) words(rest) else ""
            }
        }
        return digits[n.toInt()]
    }
}
