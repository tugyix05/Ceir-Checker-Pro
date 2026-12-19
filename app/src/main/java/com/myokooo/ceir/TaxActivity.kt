package com.myokooo.ceir

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TaxActivity : AppCompatActivity() {

    private val bg = Color.parseColor("#0A0A0B")
    private val cardBg = Color.parseColor("#141416")
    private val yellow = Color.parseColor("#FFC61A")
    private val white = Color.parseColor("#F5F5F4")
    private val gray = Color.parseColor("#A1A1AA")
    private val dim = Color.parseColor("#71717A")
    private val money = DecimalFormat("#,###")

    private var rows: List<TaxRow> = emptyList()
    private var shown: List<TaxRow> = emptyList()
    private var lastSync: Long = 0L
    private var syncing = false
    private var exporting = false
    private var selected: TaxRow? = null

    private lateinit var countText: TextView
    private lateinit var syncText: TextView
    private lateinit var searchBox: EditText
    private lateinit var noMatchText: TextView
    private lateinit var recentHeading: TextView
    private lateinit var recentRow: LinearLayout
    private lateinit var clearRecentsBtn: Button
    private lateinit var listView: ListView
    private lateinit var detailPanel: LinearLayout
    private lateinit var detailContent: LinearLayout
    private lateinit var selectedPanel: LinearLayout
    private lateinit var selectedContent: LinearLayout
    private lateinit var syncBtn: Button

    private val cacheFile get() = File(filesDir, "tax_cache.json")
    private val markerFile get() = File(filesDir, "tax_marker.log")
    private val recentsFile get() = File(filesDir, "tax_recents.json")
    private var recents: List<Triple<String, String, Long?>> = emptyList()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun card(): GradientDrawable = GradientDrawable().apply {
        setColor(cardBg); cornerRadius = dp(12).toFloat()
        setStroke(dp(1), Color.parseColor("#27272A"))
    }

    // Phone field fix exact like History: yellow left stripe curves
    // with the card corner (arc), never a straight bar. Layer list:
    // bottom #FFC400 radius 12dp, top fill inset left 3dp radius
    // 12dp, stroke 1dp. Visible stripe is the 3dp arc at the left.
    private fun taxCardBackground(fill: Int, strokeColor: Int): LayerDrawable {
        val bottom = GradientDrawable().apply {
            setColor(Color.parseColor("#FFC400")); cornerRadius = dp(12).toFloat()
        }
        val top = GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(12).toFloat()
            setStroke(dp(1), strokeColor)
        }
        return LayerDrawable(arrayOf(bottom, top)).apply {
            setLayerInset(1, dp(3), 0, 0, 0)
        }
    }

    // Returns outer card (add to parent) to inner content (add children).
    // Text inset stays 21dp (pad 16) / 19dp (pad 14) exact: left
    // padding = 3dp stripe + pad + 2dp, so removing the old bar View
    // never shifts text, clips, or covers tap area.
    private fun taxCard(pad: Int = 16): Pair<LinearLayout, LinearLayout> {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = taxCardBackground(cardBg, Color.parseColor("#26262B"))
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3 + pad + 2), dp(pad), dp(pad), dp(pad))
        }
        outer.addView(inner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        return outer to inner
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    // framed = Details + Close only (Phone direct): yellow frame
    // stroke 1.5dp #FFC400 radius 14dp, fill/text/heights unchanged.
    // Sync stays unframed, Export filled yellow unchanged; the shared
    // style must never frame Sync (framed defaults false).
    private fun actionButton(text: String, filled: Boolean,
                             framed: Boolean = false): Button = Button(this).apply {
        this.text = text; textSize = 14f; isAllCaps = false
        setTextColor(if (filled) Color.parseColor("#131300") else gray)
        background = GradientDrawable().apply {
            setColor(if (filled) yellow else Color.TRANSPARENT)
            cornerRadius = if (framed) dp(14).toFloat() else dp(10).toFloat()
            if (framed) setStroke(
                (1.5f * resources.displayMetrics.density).toInt(),
                Color.parseColor("#FFC400"))
            else if (!filled) setStroke(dp(1), Color.parseColor("#3F3F46"))
        }
        stateListAnimator = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(bg)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("CEIR အခွန်ကျသင့်ငွေ စစ်ဆေးရန်", 18f, white, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        syncBtn = actionButton("Sync", false)
        syncBtn.setOnClickListener { syncNow(manual = true) }
        header.addView(syncBtn, LinearLayout.LayoutParams(dp(84), dp(44)))
        root.addView(header)

        countText = label("", 14f, yellow, true)
        root.addView(countText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        syncText = label("", 12f, dim)
        root.addView(syncText)

        searchBox = EditText(this).apply {
            hint = "ဖုန်းမော်ဒယ်ရှာဖွေရန်"
            setHintTextColor(dim); setTextColor(white); textSize = 16f
            background = card(); setPadding(dp(14), dp(12), dp(14), dp(12))
            isSingleLine = true
        }
        root.addView(searchBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        noMatchText = label(
            "ကျေးဇူးပြု၍ model name သို့မဟုတ် စာလုံးပေါင်းမှန်ကန်စွာ ရိုက်နှိပ်ပြီး ပြန်လည်ရှာဖွေပေးပါဦး။",
            14f, gray
        ).apply { visibility = View.GONE; gravity = Gravity.CENTER; setPadding(dp(8), dp(24), dp(8), dp(24)) }
        root.addView(noMatchText)

        // Phone mockup exact: Recent searches header row, Clear pill
        // at right, shown only when recents exist. Header text gives
        // way (weight) before Clear is squeezed; tap height 40dp.
        recentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(dp(2), dp(14), dp(2), dp(2))
        }
        recentHeading = label("Recent searches", 14f, dim, true)
        recentRow.addView(recentHeading, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        clearRecentsBtn = Button(this).apply {
            text = "Clear"; textSize = 14f; isAllCaps = false
            setTextColor(Color.parseColor("#FFC400"))
            minHeight = dp(40); minimumHeight = dp(40)
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#FFC400"))
            }
            stateListAnimator = null
            setOnClickListener { clearRecents() }
        }
        recentRow.addView(clearRecentsBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        root.addView(recentRow)

        listView = ListView(this).apply {
            divider = null; setBackgroundColor(bg)
            setOnItemClickListener { _, _, pos, _ -> showSelected(shown[pos]) }
        }
        root.addView(listView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(8) })

        // Selected model card replaces the list; Details button only.
        selectedPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
        }
        selectedContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(bg)
        }
        val selectedScroll = ScrollView(this).apply { addView(selectedContent) }
        selectedPanel.addView(selectedScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(10) })
        // Details pinned outside the card scroll: never covered/below fold.
        val detailsBtn = actionButton("ⓘ Details", false, framed = true)
        detailsBtn.setOnClickListener { selected?.let { showDetails(it) } }
        selectedPanel.addView(detailsBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
        ).apply { topMargin = dp(10) })
        root.addView(selectedPanel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // Detail panel replaces the list; Export at top, Close at bottom,
        // scroll content in the middle so no button is ever covered.
        detailPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
        }
        val exportBtn = actionButton("↓ Export JPG", true)
        exportBtn.setOnClickListener { exportDetail() }
        detailPanel.addView(exportBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(10) })
        detailContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(cardBg)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(detailContent) }
        detailPanel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(10) })
        val closeBtn = actionButton("ပိတ်မည် (Close)", false, framed = true)
        closeBtn.setOnClickListener { hideDetails() }
        detailPanel.addView(closeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(10) })
        root.addView(detailPanel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = applyFilter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        loadCache()
        loadRecents()
        applyFilter()
        // Auto-check at most once per 24h.
        if (System.currentTimeMillis() - lastSync > 24L * 60 * 60 * 1000) {
            syncNow(manual = false)
        }
    }

    private fun marker(msg: String) {
        try {
            markerFile.appendText("${System.currentTimeMillis()} $msg\n")
        } catch (e: Exception) {
            Log.e("CEIR_TAX", "marker fail", e)
        }
        Log.d("CEIR_TAX", msg)
    }

    private fun loadCache() {
        try {
            if (cacheFile.exists()) {
                val obj = JSONObject(cacheFile.readText())
                val arr = obj.getJSONArray("rows")
                val loaded = mutableListOf<TaxRow>()
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val tax = if (r.isNull("tax_ks")) null else r.getLong("tax_ks")
                    loaded.add(TaxRow(r.getString("brand"), r.getString("model"), tax))
                }
                if (loaded.isNotEmpty()) {
                    rows = loaded
                    lastSync = obj.optLong("last_sync", 0L)
                    updateCount()
                    return
                }
            }
        } catch (e: Exception) {
            marker("cache load fail: ${e.message}")
        }
        // First install: bundled source data.
        try {
            val text = assets.open("ceir-tax-db.json").bufferedReader().readText()
            val arr = JSONObject(text).getJSONArray("rows")
            val loaded = mutableListOf<TaxRow>()
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                val tax = if (r.isNull("tax_ks")) null else r.getLong("tax_ks")
                loaded.add(TaxRow(r.getString("brand"), r.getString("model"), tax))
            }
            rows = loaded
        } catch (e: Exception) {
            marker("bundled load fail: ${e.message}")
            rows = emptyList()
        }
        updateCount()
    }

    private fun updateCount() {
        countText.text = if (rows.isEmpty()) {
            "Model အရေအတွက် မသိရသေး"
        } else {
            "ရှာဖွေနိုင်သည့်အရေအတွက်: ${TaxLogic.modelCount(rows)}"
        }
        syncText.text = if (lastSync > 0) {
            "Last sync: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(lastSync))
        } else ""
    }

    private fun applyFilter() {
        val q = searchBox.text.toString().trim().lowercase(Locale.ROOT)
        shown = if (q.isEmpty()) {
            // Phone direct 2026-12-18: no device list by default,
            // recent searches only. Typing shows matches only.
            recents.mapNotNull { (brand, model, taxKs) ->
                val sameKey = rows.filter {
                    TaxLogic.key(it.brand, it.model) == TaxLogic.key(brand, model)
                }
                // Exact Brand+Model+tax_ks first; exact gone + unique row
                // shows new amount; exact gone + 2+ rows drops quietly,
                // never guess which duplicate was meant.
                sameKey.firstOrNull { it.taxKs == taxKs }
                    ?: if (sameKey.size == 1) sameKey[0] else null
            }
        } else rows.filter {
            (it.brand + " " + it.model).lowercase(Locale.ROOT).contains(q)
        }
        recentRow.visibility =
            if (q.isEmpty() && shown.isNotEmpty() &&
                detailPanel.visibility != View.VISIBLE &&
                selectedPanel.visibility != View.VISIBLE)
                View.VISIBLE else View.GONE
        noMatchText.visibility = if (shown.isEmpty() && q.isNotEmpty()) View.VISIBLE else View.GONE
        listView.adapter = object : ArrayAdapter<TaxRow>(this, 0, shown) {
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val row = getItem(pos)!!
                val (box, boxInner) = taxCard(14)
                boxInner.setPadding(dp(3 + 14 + 2), dp(10), dp(14), dp(10))
                boxInner.addView(label(row.model, 16f, white, true))
                val taxText = if (row.taxKs == null) "0 ကျပ် (Ks)"
                    else "${money.format(row.taxKs)} ကျပ် (Ks)"
                boxInner.addView(label("${row.brand}  •  $taxText", 13f, gray))
                val outer = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(4), 0, dp(4)); addView(box)
                }
                return outer
            }
        }
    }

    private fun loadRecents() {
        try {
            if (recentsFile.exists()) {
                val arr = JSONArray(recentsFile.readText())
                val loaded = mutableListOf<Triple<String, String, Long?>>()
                for (i in 0 until arr.length()) {
                    try {
                        val o = arr.getJSONObject(i)
                        val tax = if (!o.has("tax_ks") || o.isNull("tax_ks")) null
                            else o.getLong("tax_ks")
                        loaded.add(Triple(o.getString("brand"), o.getString("model"), tax))
                    } catch (e: Exception) {
                        // Corrupt entry dropped quietly, never crash.
                    }
                }
                recents = loaded.take(RECENTS_CAP)
            }
        } catch (e: Exception) {
            marker("recents load fail: ${e.message}")
            recents = emptyList()
        }
    }

    private fun addRecent(row: TaxRow) {
        val k = TaxLogic.key(row.brand, row.model)
        recents = (listOf(Triple(row.brand, row.model, row.taxKs)) +
            recents.filter {
                !(TaxLogic.key(it.first, it.second) == k && it.third == row.taxKs)
            }).take(RECENTS_CAP)
        try {
            val arr = JSONArray()
            for ((brand, model, taxKs) in recents) {
                arr.put(JSONObject().apply {
                    put("brand", brand); put("model", model)
                    if (taxKs == null) put("tax_ks", JSONObject.NULL) else put("tax_ks", taxKs)
                })
            }
            recentsFile.writeText(arr.toString())
        } catch (e: Exception) {
            marker("recents save fail: ${e.message}")
        }
    }

    // Clear recents only: write empty list to the recents file
    // alone (never whole prefs/cache/meta/last-sync). UI hides
    // only after persisted clear succeeds; failure keeps recents
    // shown + marker, never false cleared. No dialog, no undo.
    // Search text/results, count, selected/Details untouched.
    private fun clearRecents() {
        try {
            recentsFile.writeText("[]")
        } catch (e: Exception) {
            marker("recents clear fail: ${e.message}")
            return
        }
        recents = emptyList()
        applyFilter()
    }

    private fun innerCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = card()
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    private fun cardParams(top: Int = 10) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun showSelected(row: TaxRow) {
        selected = row
        addRecent(row)
        selectedContent.removeAllViews()
        val (box, boxInner) = taxCard()
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val found = label("✓ ရှာဖွေသည့်မော်ဒယ် - တွေ့ရှိပါသည်", 13f,
            Color.parseColor("#43D17C"), true).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#12351F")); cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(7), dp(12), dp(7))
        }
        topRow.addView(found, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val closeX = label("×", 22f, gray).apply {
            setPadding(dp(14), dp(2), dp(2), dp(2))
            setOnClickListener { hideSelected() }
        }
        topRow.addView(closeX)
        boxInner.addView(topRow)
        boxInner.addView(label("BRAND", 12f, dim, true).apply {
            setPadding(0, dp(18), 0, 0)
        })
        boxInner.addView(label(row.brand.uppercase(Locale.ROOT), 22f, white, true))
        boxInner.addView(label("MODEL", 12f, dim, true).apply {
            setPadding(0, dp(14), 0, 0)
        })
        boxInner.addView(label(row.model, 22f, white, true))
        val taxBox = innerCard().apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#17181A")); cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#3F3F46"))
            }
        }
        taxBox.addView(label("ကျသင့်အခွန်ငွေ (TAX AMOUNT)", 13f, gray, true))
        if (row.taxKs == null) {
            taxBox.addView(label("0 ကျပ် (Ks)", 34f, yellow, true))
            taxBox.addView(label("(သုညကျပ်)", 15f, gray))
        } else {
            taxBox.addView(label("${money.format(row.taxKs)} ကျပ် (Ks)", 34f, yellow, true))
            taxBox.addView(label("(${TaxLogic.burmeseWords(row.taxKs)})", 15f, gray))
        }
        boxInner.addView(taxBox, cardParams(18))
        selectedContent.addView(box)
        listView.visibility = View.GONE
        noMatchText.visibility = View.GONE
        recentRow.visibility = View.GONE
        detailPanel.visibility = View.GONE
        selectedPanel.visibility = View.VISIBLE
    }

    private fun hideSelected() {
        selectedPanel.visibility = View.GONE
        detailPanel.visibility = View.GONE
        listView.visibility = View.VISIBLE
        applyFilter()
    }

    private fun breakdownRow(chip: String, title: String, sub: String,
                             amount: Long, green: Boolean = false): LinearLayout {
        val (rowBox, rowInner) = taxCard(14)
        rowInner.orientation = LinearLayout.HORIZONTAL
        rowInner.gravity = Gravity.CENTER_VERTICAL
        rowInner.setPadding(dp(3 + 14 + 2), dp(12), dp(14), dp(12))
        val chipView = label(chip, 14f,
            if (green) Color.parseColor("#43D17C") else yellow, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232628")); cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        rowInner.addView(chipView, LinearLayout.LayoutParams(dp(52),
            ViewGroup.LayoutParams.WRAP_CONTENT))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(title, 15f, white))
        texts.addView(label(sub, 13f, gray))
        rowInner.addView(texts, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginStart = dp(12) })
        rowInner.addView(label("${money.format(amount)} Ks", 16f,
            if (green) Color.parseColor("#43D17C") else yellow, true))
        return rowBox
    }

    private fun showDetails(row: TaxRow) {
        selected = row
        detailContent.removeAllViews()
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("အခွန်အသေးစိတ်", 20f, white, true))
        titles.addView(label("Tax Calculation Details", 13f, gray))
        headRow.addView(titles, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headRow.addView(label("×", 22f, gray).apply {
            setPadding(dp(14), dp(2), dp(2), dp(2))
            setOnClickListener { hideDetails() }
        })
        detailContent.addView(headRow)
        val (idBox, idInner) = taxCard()
        idInner.addView(label(row.brand.uppercase(Locale.ROOT), 13f, gray, true))
        idInner.addView(label(row.model, 18f, white, true))
        detailContent.addView(idBox, cardParams())
        if (row.taxKs == null) {
            val (zeroBox, zeroInner) = taxCard()
            zeroInner.addView(label("ကျသင့်အခွန်ငွေ (TAX AMOUNT)", 13f, gray, true))
            zeroInner.addView(label("0 ကျပ် (Ks)", 30f, yellow, true))
            zeroInner.addView(label("(သုညကျပ်)", 15f, gray))
            detailContent.addView(zeroBox, cardParams())
        } else {
            val tta = row.taxKs
            val b = TaxLogic.breakdown(tta)
            if (b == null) {
                marker("breakdown guard withheld tta=$tta model=${row.model}")
                val (ttaBox, ttaInner) = taxCard()
                ttaInner.addView(label("စုစုပေါင်းအခွန် (Total Tax Amount - TTA)", 13f, gray, true))
                ttaInner.addView(label("${money.format(tta)} ကျပ် (Ks)", 30f, yellow, true))
                detailContent.addView(ttaBox, cardParams())
            } else {
                val (bpBox, bpInner) = taxCard()
                bpInner.addView(label("အခြေခံဖုန်းတန်ဖိုး", 15f, white))
                bpInner.addView(label("Base Price", 13f, gray))
                bpInner.addView(label("${money.format(b.bp)} Ks (MMK)", 30f, yellow, true))
                bpInner.addView(label(TaxLogic.burmeseWords(b.bp), 14f, gray))
                detailContent.addView(bpBox, cardParams())
                val (airBox, airInner) = taxCard()
                // Airport overwrite carries the same 3dp arc layer
                // with its own fill/stroke; stripe never vanishes.
                airBox.background = taxCardBackground(
                    Color.parseColor("#17150D"), Color.parseColor("#8A6D00"))
                val airHead = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                }
                val airTitles = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                }
                airTitles.addView(label("✈ လေဆိပ်အကောက်ခွန်", 15f, white))
                airTitles.addView(label("Airport Custom Tax (PD Form)", 13f, gray))
                airHead.addView(airTitles, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                airHead.addView(label("CD + CT", 12f, Color.parseColor("#131300"), true).apply {
                    background = GradientDrawable().apply {
                        setColor(yellow); cornerRadius = dp(9).toFloat()
                    }
                    setPadding(dp(9), dp(4), dp(9), dp(4))
                })
                airInner.addView(airHead)
                airInner.addView(label("${money.format(b.airport)} Ks (MMK)", 30f, yellow, true))
                airInner.addView(label(TaxLogic.burmeseWords(b.airport), 14f, gray))
                airInner.addView(label(
                    "Airport Custom Tax သည် CD + CT ဖြင့် တွက်ချက်ထားခြင်းဖြစ်ပြီး " +
                        "RF မပါဝင်ပါ။ လေဆိပ်တွင် PD Form ဖြင့် ကြေညာတင်သွင်းသော " +
                        "ဖုန်းများအတွက်သာ သက်ဆိုင်ပါသည်။",
                    13f, gray
                ).apply {
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#050607")); cornerRadius = dp(10).toFloat()
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }, cardParams(12))
                detailContent.addView(airBox, cardParams())
                detailContent.addView(label("အခွန်အစိတ်အပိုင်းများ (Tax Breakdown)",
                    15f, white, true).apply { setPadding(dp(2), dp(18), dp(2), dp(2)) })
                detailContent.addView(breakdownRow("CD", "အကောက်ခွန်",
                    "Customs Duty (BP × 5%)", b.cd), cardParams(8))
                detailContent.addView(breakdownRow("CT", "ကုန်သွယ်လုပ်ငန်းခွန်",
                    "Commercial Tax (5% of BP + CD)", b.ct), cardParams(8))
                detailContent.addView(breakdownRow("RF", "ဒဏ်ကြေး",
                    "Redemption Fine (BP × 25%)", b.rf), cardParams(8))
                detailContent.addView(breakdownRow("TTA", "ပုံမှန် စုစုပေါင်းအခွန်",
                    "Standard TTA (CD + CT + RF)", b.tta, green = true), cardParams(8))
                detailContent.addView(label(
                    "မှတ်ချက်: CT (ကုန်သွယ်လုပ်ငန်းခွန်) ၏ ပုံသေနည်းမှာ " +
                        "CT = 5% of (BP + CD) ဖြစ်ပါသည်။",
                    13f, gray
                ).apply { setPadding(dp(2), dp(14), dp(2), dp(2)) })
            }
        }
        selectedPanel.visibility = View.GONE
        listView.visibility = View.GONE
        noMatchText.visibility = View.GONE
        recentRow.visibility = View.GONE
        detailPanel.visibility = View.VISIBLE
    }

    private fun hideDetails() {
        detailPanel.visibility = View.GONE
        val row = selected
        if (row != null) showSelected(row) else hideSelected()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            detailPanel.visibility == View.VISIBLE -> hideDetails()
            selectedPanel.visibility == View.VISIBLE -> hideSelected()
            else -> super.onBackPressed()
        }
    }

    private fun syncNow(manual: Boolean) {
        if (syncing) return
        syncing = true
        syncBtn.isEnabled = false
        syncBtn.text = "Sync…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { fetchAndMerge() }
            syncing = false
            syncBtn.isEnabled = true
            syncBtn.text = "Sync"
            if (result == null) {
                applyFilter()
                if (manual) Toast.makeText(this@TaxActivity, "Sync ✓", Toast.LENGTH_SHORT).show()
            } else {
                marker("sync fail: $result")
                if (manual) Toast.makeText(this@TaxActivity, "Sync Fail: $result", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Returns null on success, error text on failure. Old cache and
    // last-sync stay untouched on every failure path.
    private fun fetchAndMerge(): String? {
        return try {
            val url = URL(SYNC_URL)
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 20000
            if (conn.responseCode != 200) return "HTTP ${conn.responseCode}"
            val body = conn.inputStream.bufferedReader().readText()
            val arr = JSONArray(body)
            val raw = mutableListOf<Triple<String, String, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: return "row $i not object"
                var brand = ""; var model = ""; var tax = ""
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val lk = k.lowercase(Locale.ROOT)
                    val v = if (o.isNull(k)) "" else o.optString(k)
                    when {
                        lk.contains("brand") -> brand = v
                        lk.contains("model") -> model = v
                        lk.contains("tax") -> tax = v
                    }
                }
                raw.add(Triple(brand, model, tax))
            }
            val clean = TaxLogic.cleanAndCheck(raw)
            if (clean.error != null) return clean.error
            val merged = TaxLogic.merge(rows, clean.rows)
                ?: return "model count would drop"
            saveCache(merged)
            rows = merged
            lastSync = System.currentTimeMillis()
            runOnUiThread { updateCount() }
            marker("sync ok rows=${merged.size} models=${TaxLogic.modelCount(merged)}")
            null
        } catch (e: Exception) {
            e.message ?: "network error"
        }
    }

    private fun saveCache(toSave: List<TaxRow>) {
        val arr = JSONArray()
        for (r in toSave) {
            arr.put(JSONObject().apply {
                put("brand", r.brand); put("model", r.model)
                if (r.taxKs == null) put("tax_ks", JSONObject.NULL) else put("tax_ks", r.taxKs)
            })
        }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(arr.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val obj = JSONObject().apply {
            put("rows", arr)
            put("last_sync", System.currentTimeMillis())
            put("hash", hash)
        }
        val tmp = File(filesDir, "tax_cache.json.tmp")
        tmp.writeText(obj.toString())
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.writeText(obj.toString()); tmp.delete()
        }
    }

    private fun exportDetail() {
        val row = selected ?: return
        if (exporting) return
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 77
            )
            return
        }
        exporting = true
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    val bitmap = renderDetail()
                    writeJpg(bitmap, row.model)
                    bitmap.recycle()
                    null
                } catch (e: Exception) {
                    marker("export fail: ${e.message}")
                    e.message ?: "export error"
                }
            }
            exporting = false
            if (error == null) {
                Toast.makeText(this@TaxActivity,
                    "JPG သိမ်းပြီး — Downloads/ceir-scanner/", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@TaxActivity, "Export Fail: $error", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 77) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                exportDetail()
            } else {
                Toast.makeText(this, "Export Fail: permission denied", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun renderDetail(): Bitmap {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(
            detailContent.width.coerceAtLeast(dp(320)), View.MeasureSpec.EXACTLY
        )
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        detailContent.measure(widthSpec, heightSpec)
        val w = detailContent.measuredWidth
        val h = detailContent.measuredHeight
        detailContent.layout(0, 0, w, h)
        val scale = minOf(1f, 1440f / w, 6000f / h)
        val outW = (w * scale).toInt().coerceAtLeast(1)
        val outH = (h * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(cardBg)
        canvas.scale(scale, scale)
        detailContent.draw(canvas)
        return bitmap
    }

    private fun sanitize(name: String): String {
        var s = name.replace(Regex("[^A-Za-z0-9-]"), "-")
            .replace(Regex("-+"), "-").trim('-')
        if (s.length > 40) s = s.substring(0, 40).trim('-')
        return if (s.isEmpty()) "model" else s
    }

    private fun writeJpg(bitmap: Bitmap, model: String) {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val base = "tax_${sanitize(model)}_$ts"
        if (Build.VERSION.SDK_INT >= 29) {
            var attempt = 0
            while (true) {
                val name = if (attempt == 0) "$base.jpg" else "${base}_$attempt.jpg"
                val existing = contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
                    arrayOf(name, "Download/ceir-scanner/"), null
                )
                val taken = existing?.use { it.moveToFirst() } ?: false
                if (taken) { attempt++; continue }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/ceir-scanner")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri: Uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("MediaStore insert failed")
                try {
                    val out = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("open output failed")
                    out.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    contentResolver.delete(uri, null, null)
                    throw e
                }
                return
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "ceir-scanner"
            )
            if (!dir.exists()) dir.mkdirs()
            var attempt = 0
            var file = File(dir, "$base.jpg")
            while (file.exists()) {
                attempt++
                file = File(dir, "${base}_$attempt.jpg")
            }
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        }
    }

    companion object {
        private const val RECENTS_CAP = 20
        private const val SYNC_URL =
            "https://opensheet.elk.sh/12wdiepfQv8X4kjX3RSfwJvNeVdgYRBmkYDkwMI45WM0/CEIR"
    }
}
