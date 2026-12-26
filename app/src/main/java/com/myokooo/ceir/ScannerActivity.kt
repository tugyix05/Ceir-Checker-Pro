package com.myokooo.ceir

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.view.Gravity
import android.os.Bundle
import android.util.Log
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.myokooo.ceir.data.AppDatabase
import com.myokooo.ceir.data.HistoryDedupe
import com.myokooo.ceir.data.ScanEntity
import com.myokooo.ceir.sync.SyncWorker
import kotlinx.coroutines.launch
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ScannerActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var scanBand: ScanBandView
    private lateinit var cameraFrame: FrameLayout
    private lateinit var imeiResultArea: LinearLayout
    private lateinit var imei1Text: EditText
    private lateinit var imei2Text: EditText
    private lateinit var rootScroll: ScrollView
    private lateinit var hintText: TextView
    private lateinit var copyBothBtn: Button
    private lateinit var copyImei1Btn: Button
    private lateinit var copyImei2Btn: Button
    private lateinit var statusText: TextView
    private lateinit var modeBtn: TextView
    private lateinit var barcodeBtn: TextView
    private lateinit var startBtn: Button
    private lateinit var historyBtn: Button
    private lateinit var idCheckBtn: Button
    private lateinit var taxBtn: Button
    private lateinit var checkCeirBtn: Button
    private lateinit var liveIndicator: LinearLayout
    private lateinit var cameraOffPlaceholder: FrameLayout

    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null // Item 11: focus auto-detect needs it
    private var running = false
    private var cameraStarted = false
    private var markerLogged = false // vc35 band/crop marker, once per scan session
    private var mode = "ocr"

    // v5 state machine: idle (camera off) → scanning → captured
    private var scanState = "idle"

    private val detectedImeis = mutableListOf<DetectedImei>()
    private val stabilityMap = mutableMapOf<String, Int>()
    // threshold 1 ဆို stability check အဓိပ္ပာယ် မရှိ
    private val STABILITY_THRESHOLD = 3

    private val barcodeScanner = BarcodeScanning.getClient()
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    companion object {
        private const val TAG = "CEIR_Scanner"
        private const val REQUEST_CAMERA = 100
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_scanner)

            previewView = findViewById(R.id.previewView)
            scanBand = findViewById(R.id.scanBand)
            cameraFrame = findViewById(R.id.cameraFrame)
            imeiResultArea = findViewById(R.id.imeiResultArea)
            rootScroll = findViewById(R.id.rootScroll)
            hintText = findViewById(R.id.hintText)
            imei1Text = findViewById(R.id.imei1Text)
            imei2Text = findViewById(R.id.imei2Text)
            copyBothBtn = findViewById(R.id.copyBothBtn)
            copyImei1Btn = findViewById(R.id.copyImei1Btn)
            copyImei2Btn = findViewById(R.id.copyImei2Btn)
            // vc36: MaterialButton ignores android:backgroundTint; clear tint
            // in code too so bg_btn_copy_tint renders its own #3A3005.
            (copyBothBtn as? MaterialButton)?.backgroundTintList = null
            (copyImei1Btn as? MaterialButton)?.backgroundTintList = null
            (copyImei2Btn as? MaterialButton)?.backgroundTintList = null
            statusText = findViewById(R.id.statusText)
            modeBtn = findViewById(R.id.modeBtn)
            barcodeBtn = findViewById(R.id.barcodeBtn)
            startBtn = findViewById(R.id.startBtn)
            historyBtn = findViewById(R.id.historyBtn)
            idCheckBtn = findViewById(R.id.idCheckBtn)
            taxBtn = findViewById(R.id.taxBtn)
            checkCeirBtn = findViewById(R.id.checkCeirBtn)
            liveIndicator = findViewById(R.id.liveIndicator)
            cameraOffPlaceholder = findViewById(R.id.cameraOffPlaceholder)

            cameraExecutor = Executors.newSingleThreadExecutor()

            // Item 8 — match History density: scale scanner rows with screen size
            applyDensity()
            rootScroll.post { fitScreen() }
            rootScroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitScreen() }

            // v5: camera does NOT auto-start — user taps Start Scanning
            showCameraOffState()
            setupManualInput()
            updateInputState()

            // Mode switch: seamless — processImage reads `mode` per frame,
            // so switching mid-scan auto-stops one analyzer and starts the other.
            // No re-press of Start Scanning needed.
            modeBtn.setOnClickListener {
                if (mode == "ocr") return@setOnClickListener
                mode = "ocr"
                updateTabUI()
                Toast.makeText(this, "Mode: OCR", Toast.LENGTH_SHORT).show()
            }

            barcodeBtn.setOnClickListener {
                if (mode == "barcode") return@setOnClickListener
                mode = "barcode"
                updateTabUI()
                Toast.makeText(this, "Mode: BARCODE", Toast.LENGTH_SHORT).show()
            }

            // Start / Stop / Scan Again toggle
            startBtn.setOnClickListener {
                hideKeyboard()
                when (scanState) {
                    "idle" -> {
                        if (cameraStarted) return@setOnClickListener
                        if (allPermissionsGranted()) {
                            startCamera()
                        } else {
                            ActivityCompat.requestPermissions(
                                this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA
                            )
                        }
                    }
                    "scanning" -> stopScan()
                    "captured" -> {
                        // Scan Again — camera still bound, just re-arm analysis
                        resetDetected()
                        startScanning()
                    }
                }
            }

            historyBtn.setOnClickListener {
                startActivity(Intent(this, HistoryActivity::class.java))
            }

            idCheckBtn.setOnClickListener {
                MainActivity.resetSignal = false
                startActivity(android.content.Intent(this, MainActivity::class.java).apply {
                    putExtra("idCheck", true)
                })
            }

            taxBtn.setOnClickListener {
                startActivity(Intent(this, TaxActivity::class.java))
            }

            // Copy both — Item 10: MUST follow slot order (assignSlots), never
            // detection order. IMEI 2 detected first is still copied as IMEI 2.
            copyBothBtn.setOnClickListener {
                val both = listOf(imei1Text.text.toString(), imei2Text.text.toString())
                    .filter { isValidBox(it) }.joinToString("\n")
                if (both.isNotEmpty()) copyWithFeedback(both, copyBothBtn, "COPY BOTH")
            }
            copyImei1Btn.setOnClickListener {
                val v = imei1Text.text.toString()
                if (isValidBox(v)) copyWithFeedback(v, copyImei1Btn, "COPY")
            }
            copyImei2Btn.setOnClickListener {
                val v = imei2Text.text.toString()
                if (isValidBox(v)) copyWithFeedback(v, copyImei2Btn, "COPY")
            }

            checkCeirBtn.setOnClickListener {
                try {
                    hideKeyboard()
                    val imei1 = imei1Text.text.toString()
                    val imei2 = imei2Text.text.toString()
                    if (checkEnabled(imei1, imei2)) {
                        // Fresh check session must not inherit a stale reset signal
                        // (otherwise the new MainActivity would finish itself on resume).
                        MainActivity.resetSignal = false
                        // CEIR TEST build: WebView path front-and-centre (no Kiwi handoff)
                        startActivity(android.content.Intent(this, MainActivity::class.java).apply {
                            putExtra("imei1", imei1); putExtra("imei2", imei2)
                        })
                        // NOTE: no finish() — Back from result returns here with IMEIs preserved
                    } else {
                        Toast.makeText(this, "IMEI မရှိသေးပါ", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "checkCeirBtn error", e)
                    Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "onCreate error", e)
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Item 8 — Scanner matches History density: scale IMEI rows, buttons and
     * status text with the same screen-size factor.
     */
    private fun applyDensity() {
        try {
            val f = DensityUtils.screenFactor(this)
            if (f < 0.99f || f > 1.01f) {
                val auto = android.util.TypedValue.COMPLEX_UNIT_SP
                imei1Text.setAutoSizeTextTypeUniformWithConfiguration(
                    minOf(8, (10 * f).toInt()), (14 * f).toInt(), 1, auto)
                imei2Text.setAutoSizeTextTypeUniformWithConfiguration(
                    minOf(8, (10 * f).toInt()), (14 * f).toInt(), 1, auto)
                DensityUtils.scaledSp(copyBothBtn, 12f, f)
                DensityUtils.scaledSp(copyImei1Btn, 12f, f)
                DensityUtils.scaledSp(copyImei2Btn, 12f, f)
                DensityUtils.scaledSp(statusText, 13f, f)
            }
        } catch (e: Exception) {
            Log.e(TAG, "applyDensity error", e)
        }
    }

    private fun copyWithFeedback(text: String, btn: Button, original: String) {        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("IMEI", text))
            btn.text = "✓ Copied"
            btn.postDelayed({ btn.text = original }, 1500)
            Toast.makeText(this, "Copy ✓", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "copyWithFeedback error", e)
        }
    }

    private fun showCameraOffState() {
        scanState = "idle"
        setCameraSize(true)
        cameraFrame.visibility = View.VISIBLE
        imeiResultArea.visibility = View.VISIBLE
        // Hide the preview surface: after unbindAll() PreviewView keeps its last
        // frame frozen on screen — GONE guarantees plain black, no stale image.
        previewView.visibility = View.GONE
        cameraOffPlaceholder.visibility = View.VISIBLE
        liveIndicator.visibility = View.GONE
        hintText.visibility = View.GONE
        checkCeirBtn.visibility = View.VISIBLE
        scanBand.scanning = false
        scanBand.dimmed = false
        startBtn.visibility = View.VISIBLE
        startBtn.text = "▶ Start Scanning"
        startBtn.background = ContextCompat.getDrawable(this, R.drawable.bg_btn_accent)
        startBtn.setTextColor(0xFF0B0F19.toInt())
    }

    private fun showScanningState() {
        scanState = "scanning"
        setCameraSize(true)
        cameraFrame.visibility = View.VISIBLE
        imeiResultArea.visibility = View.VISIBLE
        previewView.visibility = View.VISIBLE
        cameraOffPlaceholder.visibility = View.GONE
        liveIndicator.visibility = View.VISIBLE
        hintText.visibility = View.VISIBLE
        checkCeirBtn.visibility = View.VISIBLE
        scanBand.scanning = true
        scanBand.dimmed = true
        startBtn.visibility = View.VISIBLE
        startBtn.text = "⏹ Stop Scanning"
        startBtn.background = ContextCompat.getDrawable(this, R.drawable.bg_btn_danger_ghost)
        startBtn.setTextColor(0xFFFFC400.toInt())
    }

    private fun showCapturedState() {
        if (scanState == "captured") return
        scanState = "captured"
        // Scan-save (2026-11-21): scan alone saves to History now.
        saveScannedToHistory()
        // camera preview ဆက်ပြ (LIVE badge ပါ), detected card အောက်မှာပြ
        setCameraSize(false)
        cameraFrame.visibility = View.VISIBLE
        imeiResultArea.visibility = View.VISIBLE
        previewView.visibility = View.VISIBLE
        cameraOffPlaceholder.visibility = View.GONE
        liveIndicator.visibility = View.VISIBLE
        hintText.visibility = View.VISIBLE
        checkCeirBtn.visibility = View.VISIBLE
        scanBand.scanning = false
        scanBand.dimmed = true
        startBtn.visibility = View.VISIBLE
        startBtn.text = "↻ Scan Again"
        startBtn.background = ContextCompat.getDrawable(this, R.drawable.bg_btn_ghost)
        startBtn.setTextColor(0xFFFFC400.toInt())
    }

    /**
     * No-scroll layout: the camera card is a fixed 300dp when idle/scanning,
     * and compacts to 150dp once results are shown so everything (IMEI rows,
     * Check CEIR, bottom buttons) stays visible without scrolling.
     * The ScanBandView overlay keeps its fractional band, so the ML Kit crop
     * rect stays aligned at any preview size.
     */
    private fun setCameraSize(expanded: Boolean) { fitScreen() }

    // vc35 screen fit: camera = viewport - fixedContent, clamp 150..220dp;
    // leftover (taller screens/tablet, accepted) split evenly over 7 section
    // gaps so no dead band; short screens (e.g. Redmi 7A) keep 150dp + scroll.
    // Keyboard: viewport shrinks -> camera 150dp, gaps base, scroll keeps the
    // typed box visible (adjustResize + focus scroll in setupManualInput).
    private var lastFitKey = ""
    private fun fitScreen() {
        try {
            if (rootScroll.height <= 0) return
            val density = resources.displayMetrics.density
            val viewportDp = rootScroll.height / density
            val gapViews = listOf(
                findViewById<View>(R.id.headerLayout) to 4f,
                findViewById<View>(R.id.tabsLayout) to 12f,
                cameraFrame to 12f,
                startBtn to 10f,
                imeiResultArea to 10f,
                checkCeirBtn to 10f,
                findViewById<View>(R.id.bottomRow) to 10f
            )
            val fixedViews = listOf(
                findViewById<View>(R.id.headerLayout),
                findViewById<View>(R.id.subtitleText),
                findViewById<View>(R.id.tabsLayout),
                startBtn, imeiResultArea, checkCeirBtn,
                findViewById<View>(R.id.bottomRow)
            )
            var fixedDp = 32f + 2f // root padding + subtitle margin
            for (v in fixedViews) fixedDp += v.height / density
            for ((_, base) in gapViews) fixedDp += base
            val extra = viewportDp - fixedDp
            val cameraDp = extra.coerceIn(150f, 220f)
            val perGap = ((extra - cameraDp).coerceAtLeast(0f)) / 7f
            val key = "${viewportDp.toInt()}/${cameraDp.toInt()}/${(perGap * 10).toInt()}"
            if (key == lastFitKey) return
            lastFitKey = key
            val lp = cameraFrame.layoutParams as LinearLayout.LayoutParams
            lp.height = (cameraDp * density).toInt()
            lp.weight = 0f
            cameraFrame.layoutParams = lp
            for ((v, base) in gapViews) {
                val p = v.layoutParams as LinearLayout.LayoutParams
                p.topMargin = ((base + perGap) * density).toInt()
                v.layoutParams = p
            }
            Log.d(TAG, "MARKER fit viewportDp=${viewportDp.toInt()} fixedDp=${fixedDp.toInt()} cameraDp=${cameraDp.toInt()} perGapDp=${"%.1f".format(perGap)}")
        } catch (e: Exception) {
            Log.e(TAG, "fitScreen error", e)
        }
    }

    // vc35 marker: band rect (frame px) vs crop rect (bitmap px), preview and
    // analysis stream sizes, rotation. No IMEI values. Stored for MainActivity
    // log/export and Logcat tag CEIR_MARKER.
    private fun logBandCropMarker(imageProxy: ImageProxy, bmpW: Int, bmpH: Int) {
        if (markerLogged) return
        markerLogged = true
        try {
            val band = scanBand.bandRectPx()
            val cropL = (bmpW * CropUtils.CROP_X).toInt()
            val cropT = (bmpH * CropUtils.CROP_Y).toInt()
            val cropW = (bmpW * CropUtils.CROP_W).toInt()
            val cropH = (bmpH * CropUtils.CROP_H).toInt()
            val msg = "MARKER band frame=${cameraFrame.width}x${cameraFrame.height} " +
                "bandRect=${band.left.toInt()},${band.top.toInt()},${band.right.toInt()},${band.bottom.toInt()} " +
                "preview=${previewView.width}x${previewView.height} " +
                "analysis=${imageProxy.width}x${imageProxy.height} bitmap=${bmpW}x${bmpH} " +
                "cropRect=$cropL,$cropT,${cropL + cropW},${cropT + cropH} " +
                "rotation=${imageProxy.imageInfo.rotationDegrees} mode=$mode"
            Log.d("CEIR_MARKER", msg)
            getSharedPreferences("ceir_marker", MODE_PRIVATE).edit()
                .putString("last_marker", msg).apply()
        } catch (e: Exception) {
            Log.e(TAG, "marker error", e)
        }
    }

    private fun updateTabUI() {
        if (mode == "ocr") {
            modeBtn.background = ContextCompat.getDrawable(this, R.drawable.bg_toggle_selected)
            modeBtn.setTextColor(0xFFFFC400.toInt())
            barcodeBtn.background = ContextCompat.getDrawable(this, android.R.color.transparent)
            barcodeBtn.setTextColor(0xFF64748B.toInt())
        } else {
            barcodeBtn.background = ContextCompat.getDrawable(this, R.drawable.bg_toggle_selected)
            barcodeBtn.setTextColor(0xFFFFC400.toInt())
            modeBtn.background = ContextCompat.getDrawable(this, android.R.color.transparent)
            modeBtn.setTextColor(0xFF64748B.toInt())
        }
    }

    private fun startScanning() {
        markerLogged = false
        running = true
        showScanningState()
    }

    private fun stopScan() {
        running = false
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            Log.e(TAG, "stopScan unbind error", e)
        }
        cameraStarted = false
        showCameraOffState()
    }

    /**
     * Scan-save (2026-11-21): a completed scan saves to History immediately,
     * with status/brand/model blank (unchecked row — History shows the
     * "မစစ်ရသေးဘူး" badge). No duplicate rows, ever:
     * - pair already in History → row kept untouched; a checked
     *   row's results are NEVER wiped by a re-scan (vc37 dedupe).
     * - new pair → one new unchecked row (syncStatus=0, syncs immediately
     *   via SyncWorker.scheduleNow — auto-sync needs no unlock, no check).
     * The later CEIR check updates this same row in place via
     * MainActivity.saveToDatabase (findByImeiPair), which fills the statuses
     * and clears the badge.
     */
    private fun saveScannedToHistory() {
        val (slot1, slot2) = assignSlots(detectedImeis)
        val imei1 = slot1?.value ?: return
        val imei2 = slot2?.value
        lifecycleScope.launch {
            try {
                val dao = AppDatabase.get(applicationContext).scanDao()
                val tac = TacLookup.lookup(applicationContext, imei1)
                // vc37: scan carries no result — equal/superset row is kept
                // untouched (checked results never wiped, date kept);
                // subset {A} + scan {A,B} expands that row to {A,B}.
                val probe = ScanEntity(deviceId = "", imei1 = imei1, imei2 = imei2)
                val existing = HistoryDedupe.findMatch(dao.getAllOnce(), probe)
                if (existing != null) {
                    val merged = HistoryDedupe.mergeScan(
                        existing, imei1, imei2, tac?.brand, tac?.model,
                        System.currentTimeMillis()
                    )
                    if (merged != null) dao.insert(merged)
                } else {
                    val deviceId = android.provider.Settings.Secure.getString(
                        contentResolver, android.provider.Settings.Secure.ANDROID_ID
                    ) ?: ""
                    dao.insert(ScanEntity(deviceId = deviceId, imei1 = imei1, imei2 = imei2, brand = tac?.brand, model = tac?.model))
                }
                Log.d(TAG, "scan-save: $imei1 / ${imei2 ?: "—"}")
                // Auto-sync: a scan alone must upload right away, not wait
                // for the next 15-min run or a CEIR check.
                SyncWorker.scheduleNow(applicationContext)
            } catch (e: Exception) {
                Log.e(TAG, "scan-save error", e)
            }
        }
    }

    private fun resetDetected() {
        detectedImeis.clear()
        stabilityMap.clear()
        imei1Text.setText("")
        imei2Text.setText("")
        copyBothBtn.text = "COPY BOTH"
        copyImei1Btn.text = "COPY"
        copyImei2Btn.text = "COPY"
        updateInputState()
    }

    private fun allPermissionsGranted() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA) {
            if (allPermissionsGranted()) startCamera()
            else Toast.makeText(this, "Camera permission လိုတယ်", Toast.LENGTH_LONG).show()
        }
    }

    private fun startCamera() {
        try {
            val future = ProcessCameraProvider.getInstance(this)
            future.addListener({
                try {
                    if (scanState != "idle") return@addListener
                    cameraProvider = future.get()
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        // Item 11: lower analysis resolution first — cuts per-frame
                        // YUV→Bitmap/ML Kit cost; adaptive upscale covers small text.
                        .setTargetResolution(android.util.Size(1280, 720))
                        .build()
                    analysis.setAnalyzer(cameraExecutor) { processImage(it) }

                    cameraProvider?.unbindAll()
                    camera = cameraProvider?.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )

                    try {
                        val focusAction = FocusMeteringAction.Builder(
                            previewView.meteringPointFactory.createPoint(
                                previewView.width / 2f,
                                previewView.height / 2f
                            ),
                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                        camera?.cameraControl?.startFocusAndMetering(focusAction)
                    } catch (e: Exception) {
                        Log.e(TAG, "Autofocus error", e)
                    }

                    cameraStarted = true
                    resetDetected()
                    startScanning()

                } catch (e: Exception) {
                    Log.e(TAG, "Camera bind failed", e)
                    Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (e: Exception) {
            Log.e(TAG, "startCamera error", e)
        }
    }

    private fun processImage(imageProxy: ImageProxy) {
        if (!running) { imageProxy.close(); return }

        var fullBitmap: android.graphics.Bitmap? = null
        try {
            fullBitmap = YuvUtils.imageProxyToBitmap(imageProxy)
            if (fullBitmap == null) return
            logBandCropMarker(imageProxy, fullBitmap.width, fullBitmap.height)
            val cropped = CropUtils.cropBitmap(fullBitmap) ?: return
            val rotation = imageProxy.imageInfo.rotationDegrees
            // ML Kit callbacks are async; recycle the crop when fully done.
            val onDone = {
                try { cropped.recycle() } catch (_: Exception) {}
                imageProxy.close()
            }
            if (mode == "barcode") processBarcodeFrame(cropped, rotation, onDone)
            else processOcrFrame(cropped, rotation, onDone)
        } catch (e: Exception) {
            Log.e(TAG, "processImage error", e)
            imageProxy.close()
        } finally {
            try { fullBitmap?.recycle() } catch (_: Exception) {}
        }
    }

    // ---------------- OCR (Item 11: scale + focus auto-detect) ----------------

    private fun processOcrFrame(
        cropped: android.graphics.Bitmap,
        rotation: Int,
        onDone: () -> Unit
    ) {
        val image = InputImage.fromBitmap(cropped, rotation)
        textRecognizer.process(image)
            .addOnSuccessListener { text ->
                // Line text + line top → "no labels ⇒ topmost is IMEI 1"
                val lines = text.textBlocks
                    .flatMap { block -> block.lines }
                    .map { line -> line.text to line.boundingBox?.top }
                    .sortedBy { it.second ?: Int.MAX_VALUE }
                val found = ImeiUtils.extractImeis(lines)
                if (found.isNotEmpty()) {
                    handleOcrFound(found)
                } else {
                    // Scale auto-detect: same frame, one retry at a second scale
                    // derived from detected line heights.
                    val retry = retryBitmapForScale(cropped, text)
                    if (retry != null) {
                        val yScale = cropped.height.toFloat() / retry.height
                        val rImage = InputImage.fromBitmap(retry, rotation)
                        textRecognizer.process(rImage)
                            .addOnSuccessListener { text2 ->
                                val lines2 = text2.textBlocks
                                    .flatMap { block -> block.lines }
                                    .map { line ->
                                        line.text to line.boundingBox?.top?.let {
                                            (it * yScale).toInt()
                                        }
                                    }
                                handleOcrFound(ImeiUtils.extractImeis(lines2))
                            }
                            .addOnCompleteListener {
                                try { retry.recycle() } catch (_: Exception) {}
                            }
                    } else {
                        // Focus auto-detect: blurry frame → re-trigger AF (throttled)
                        maybeRefocus(cropped)
                    }
                }
            }
            .addOnCompleteListener { onDone() }
    }

    private fun handleOcrFound(found: List<DetectedImei>) {
        for (imei in found) {
            val count = (stabilityMap[imei.value] ?: 0) + 1
            stabilityMap[imei.value] = count
            if (count >= STABILITY_THRESHOLD) {
                handleDetected(imei)
                stabilityMap[imei.value] = 0
            }
        }
    }

    /**
     * Item 11 — scale auto-detect: if text exists but no IMEI parsed, the
     * scale is likely wrong. Too-small lines → upscale; huge lines → downscale.
     * Returns a retry bitmap, or null when scale looks fine (→ try refocus).
     */
    private fun retryBitmapForScale(
        cropped: android.graphics.Bitmap,
        text: com.google.mlkit.vision.text.Text
    ): android.graphics.Bitmap? {
        return try {
            val heights = text.textBlocks
                .flatMap { it.lines }
                .mapNotNull { it.boundingBox?.height() }
                .filter { it > 0 }
            if (heights.isEmpty()) return null
            val avgH = heights.average()
            val w = cropped.width
            val h = cropped.height
            when {
                avgH < 22 -> {
                    // Text too small for ML Kit → upscale (cap 1600px long edge)
                    val s = minOf(2.2f, 1600f / maxOf(w, h))
                    if (s < 1.15f) return null
                    android.graphics.Bitmap.createScaledBitmap(
                        cropped, (w * s).toInt(), (h * s).toInt(), true
                    )
                }
                avgH > h / 3.5 -> {
                    // Text oversized (too close) → downscale
                    val s = 0.55f
                    android.graphics.Bitmap.createScaledBitmap(
                        cropped, (w * s).toInt(), (h * s).toInt(), true
                    )
                }
                else -> null
            }
        } catch (e: Exception) {
            Log.e(TAG, "retryBitmapForScale error", e)
            null
        }
    }

    private var lastRefocusAt = 0L

    /** Item 11 — focus auto-detect: blurry frame → re-trigger AF, max once per 3s. */
    private fun maybeRefocus(cropped: android.graphics.Bitmap) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRefocusAt < 3000) return
        try {
            if (!isBlurry(cropped)) return
        } catch (e: Exception) {
            return
        }
        lastRefocusAt = now
        try {
            val cam = camera ?: return
            val point = previewView.meteringPointFactory.createPoint(
                previewView.width / 2f, previewView.height / 2f
            )
            val action = FocusMeteringAction.Builder(
                point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
            cam.cameraControl.startFocusAndMetering(action)
        } catch (e: Exception) {
            Log.e(TAG, "refocus error", e)
        }
    }

    /** Laplacian variance on a 64px-wide thumb; low variance = blurry. */
    private fun isBlurry(bmp: android.graphics.Bitmap): Boolean {
        val w = 64
        val h = (64f * bmp.height / bmp.width).toInt().coerceAtLeast(16)
        val thumb = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
        try {
            val px = IntArray(w * h)
            thumb.getPixels(px, 0, w, 0, 0, w, h)
            val gray = IntArray(w * h) { i ->
                val p = px[i]
                (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 +
                        (p and 0xFF) * 114) / 1000
            }
            var sum = 0.0
            var sumSq = 0.0
            var n = 0
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val c = gray[y * w + x]
                    val l = gray[y * w + x - 1] + gray[y * w + x + 1] +
                            gray[(y - 1) * w + x] + gray[(y + 1) * w + x] - 4 * c
                    sum += l; sumSq += l * l; n++
                }
            }
            if (n == 0) return false
            val mean = sum / n
            return (sumSq / n - mean * mean) < 90
        } finally {
            try { thumb.recycle() } catch (_: Exception) {}
        }
    }

    // ---------------- Barcode (Item 10: hybrid label matching) ----------------

    private fun processBarcodeFrame(
        cropped: android.graphics.Bitmap,
        rotation: Int,
        onDone: () -> Unit
    ) {
        val image = InputImage.fromBitmap(cropped, rotation)
        barcodeScanner.process(image)
            .addOnSuccessListener { barcodes ->
                // 15-digit + Luhn filters out the SN barcode automatically
                val imeiBoxes = barcodes.mapNotNull { b ->
                    val raw = b.rawValue ?: return@mapNotNull null
                    val digits = raw.filter { it.isDigit() }
                    if (digits.length == 15 && ImeiUtils.isValidImei(digits))
                        digits to b.boundingBox
                    else null
                }
                if (imeiBoxes.isEmpty()) return@addOnSuccessListener
                // Item 10 — hybrid: OCR the SAME frame for printed IMEI1/IMEI2
                // labels; match each barcode to its nearest label ABOVE it.
                textRecognizer.process(image)
                    .addOnSuccessListener { text ->
                        val labels = text.textBlocks
                            .flatMap { it.lines }
                            .mapNotNull { line ->
                                val slot = ImeiUtils.findSlotLabel(line.text)
                                    ?: return@mapNotNull null
                                slot to line.boundingBox
                            }
                        for ((digits, box) in imeiBoxes) {
                            handleDetected(
                                DetectedImei(digits, nearestLabelAbove(box, labels), box?.top)
                            )
                        }
                    }
                    .addOnFailureListener {
                        for ((digits, box) in imeiBoxes) {
                            handleDetected(DetectedImei(digits, null, box?.top))
                        }
                    }
            }
            .addOnCompleteListener { onDone() }
    }

    /**
     * Item 10 — printed "IMEI1:"/"IMEI2:" labels sit ABOVE their barcodes.
     * Nearest label above (vertical gap, horizontal overlap) wins.
     */
    private fun nearestLabelAbove(
        box: android.graphics.Rect?,
        labels: List<Pair<Int, android.graphics.Rect?>>
    ): Int? {
        if (box == null) return null
        var bestSlot: Int? = null
        var bestDy = Int.MAX_VALUE
        for ((slot, lbox) in labels) {
            if (lbox == null) continue
            if (lbox.bottom > box.top) continue
            val overlap = minOf(lbox.right, box.right) - maxOf(lbox.left, box.left)
            if (overlap <= 0) continue
            val dy = box.top - lbox.bottom
            if (dy < bestDy) {
                bestDy = dy
                bestSlot = slot
            }
        }
        return bestSlot
    }

    private fun handleDetected(imei: DetectedImei) {
        // ✅ IMEI 15 လုံး ပြည့်မပြည့် စစ်
        if (imei.value.length != 15) return
        if (!ImeiUtils.isValidImei(imei.value)) return

        runOnUiThread {
            try {
                val existing = detectedImeis.find { it.value == imei.value }
                if (existing != null) {
                    // Re-detected with a better hint/top → upgrade the stored one
                    if (imei.slotHint != null && existing.slotHint != imei.slotHint) {
                        detectedImeis[detectedImeis.indexOf(existing)] =
                            existing.copy(
                                slotHint = imei.slotHint,
                                top = imei.top ?: existing.top
                            )
                    }
                } else {
                    detectedImeis.add(imei)
                }

                refreshSlotDisplay()

                if (detectedImeis.size >= 2 && scanState != "captured") {
                    running = false
                    showCapturedState()
                }
            } catch (e: Exception) {
                Log.e(TAG, "handleDetected error", e)
            }
        }
    }

    /**
     * Slot assignment (absolute, not detection order):
     * 1. "IMEI 1" label → IMEI 1 အသေ, "IMEI 2" label → IMEI 2 အသေ
     * 2. hint တစ်ခုပဲ ပါရင် ကျန်တဲ့ကောင်က အားနေတဲ့ slot ယူ
     * 3. hint မပါရင် အပေါ်ဆုံး (top အငယ်ဆုံး) က IMEI 1
     */
    private fun assignSlots(list: List<DetectedImei>): Pair<DetectedImei?, DetectedImei?> {
        // vc46: single scan အမြဲ box1 (iPhone / hint2 မှားဖတ်လည်း)
        if (list.size == 1) return list.first() to null
        val slot1 = list.find { it.slotHint == 1 }
        val slot2 = list.find { it.slotHint == 2 && it != slot1 }
        val remaining = list.filter { it != slot1 && it != slot2 }.toMutableList()
        fun pickTopmost(): DetectedImei? {
            if (remaining.isEmpty()) return null
            val withTop = remaining.filter { it.top != null }
            // top အငယ်ဆုံး = အပေါ်ဆုံး; top မသိရင် တွေ့တဲ့အစဉ်
            val pick = if (withTop.isNotEmpty()) withTop.minByOrNull { it.top!! }
                       else remaining.first()
            remaining.remove(pick)
            return pick
        }
        return (slot1 ?: pickTopmost()) to (slot2 ?: pickTopmost())
    }

    private fun refreshSlotDisplay() {
        // vc46: scan-owned value hint မှန်လာရင် box ရွှေ့; manual ရိုက်ထားတာ မထိ
        val (slot1, slot2) = assignSlots(detectedImeis)
        fun scanOwned(v: String) = detectedImeis.any { it.value == v }
        val cur1 = imei1Text.text.toString(); val cur2 = imei2Text.text.toString()
        if (cur1.isNotEmpty() && scanOwned(cur1) && cur1 != slot1?.value) imei1Text.setText("")
        if (cur2.isNotEmpty() && scanOwned(cur2) && cur2 != slot2?.value) imei2Text.setText("")
        if (imei1Text.text.isEmpty() && slot1 != null &&
            imei2Text.text.toString() != slot1.value) imei1Text.setText(slot1.value)
        if (imei2Text.text.isEmpty() && slot2 != null &&
            imei1Text.text.toString() != slot2.value) imei2Text.setText(slot2.value)
        updateInputState()
    }

    private fun isValidBox(v: String) = v.length == 15 && ImeiUtils.isValidImei(v)
    private fun checkEnabled(a: String, b: String): Boolean {
        val va = isValidBox(a); val vb = isValidBox(b)
        return (va && b.isEmpty()) || (vb && a.isEmpty()) || (va && vb && a != b)
    }
    private fun updateInputState() {
        if (!::imei1Text.isInitialized) return
        val a = imei1Text.text.toString(); val b = imei2Text.text.toString()
        val count = listOf(a, b).count { isValidBox(it) }.coerceAtMost(2)
        statusText.text = if (count > 0) "$count/2 ✓" else "0/2"
        val en = checkEnabled(a, b)
        checkCeirBtn.isEnabled = en
        checkCeirBtn.background = ContextCompat.getDrawable(this,
            if (en) R.drawable.bg_btn_accent else R.drawable.bg_btn_disabled)
        checkCeirBtn.setTextColor(if (en) 0xFF131300.toInt() else 0xFF71717A.toInt())
    }
    private fun hideKeyboard() {
        try {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(currentFocus?.windowToken ?: rootScroll.windowToken, 0)
            currentFocus?.clearFocus()
        } catch (_: Exception) {}
    }
    // vc34: empty box = hint 'IMEI ရိုက်ထည့်ပါ' Noto Sans Myanmar (system
    // Myanmar fallback) Regular 12sp, centered between IMEI pill and COPY.
    // Typed/scanned digits = mono bold start-aligned autosize as before.
    private fun styleImeiBox(box: EditText) {
        // vc35: placeholder AND entered/scanned digits centered exactly
        // between IMEI pill and COPY (marginStart 8dp = COPY margin 8dp).
        box.gravity = Gravity.CENTER
        if (box.text.isEmpty()) {
            box.typeface = Typeface.DEFAULT
            // vc36: hint fixed 12sp — autosize OFF first, then direct size,
            // so uniform autosize cannot shrink the placeholder.
            box.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
            box.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        } else {
            box.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            val f = DensityUtils.screenFactor(this)
            box.setAutoSizeTextTypeUniformWithConfiguration(
                minOf(8, (10 * f).toInt()).coerceAtLeast(1), (14 * f).toInt().coerceAtLeast(9),
                1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
    }
    private fun setupManualInput() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                styleImeiBox(imei1Text); styleImeiBox(imei2Text); updateInputState()
            }
        }
        styleImeiBox(imei1Text); styleImeiBox(imei2Text)
        imei1Text.addTextChangedListener(watcher); imei2Text.addTextChangedListener(watcher)
        imei1Text.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_NEXT) { imei2Text.requestFocus(); true } else false }
        imei2Text.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { hideKeyboard(); true } else false }
        for (box in listOf(imei1Text, imei2Text)) {
            box.setOnFocusChangeListener { v, has ->
                if (has) rootScroll.postDelayed({
                    rootScroll.smoothScrollTo(0, imeiResultArea.top)
                }, 250)
            }
        }
    }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val f = currentFocus
            if (f is EditText) {
                val r = android.graphics.Rect(); f.getGlobalVisibleRect(r)
                if (!r.contains(ev.rawX.toInt(), ev.rawY.toInt())) hideKeyboard()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            cameraProvider?.unbindAll()
            cameraExecutor.shutdown()
            barcodeScanner.close()
            textRecognizer.close()
        } catch (e: Exception) {
            Log.e(TAG, "onDestroy error", e)
        }
    }
}
