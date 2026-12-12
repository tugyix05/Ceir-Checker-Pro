package com.myokooo.ceir

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.myokooo.ceir.data.AppDatabase
import com.myokooo.ceir.data.ScanEntity
import com.myokooo.ceir.sync.SyncWorker
import kotlinx.coroutines.launch

class ResultActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val imei1 = uri?.getQueryParameter("imei1") ?: ""
        val imei2 = uri?.getQueryParameter("imei2")
        val s1 = uri?.getQueryParameter("s1")
        val s2 = uri?.getQueryParameter("s2")
        val brand = uri?.getQueryParameter("brand")
        val model = uri?.getQueryParameter("model")
        lifecycleScope.launch {
            try {
                val dao = AppDatabase.get(applicationContext).scanDao()
                val existing = dao.findByImeiPair(imei1, imei2)
                val deviceId = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
                if (existing != null) {
                    val sameOrder = existing.imei1 == imei1
                    dao.insert(existing.copy(
                        imei1TaxPayment = if (sameOrder) s1 else s2,
                        imei2TaxPayment = if (sameOrder) s2 else s1,
                        brand = brand ?: existing.brand,
                        model = model ?: existing.model,
                        scannedAt = System.currentTimeMillis(),
                        syncStatus = 0
                    ))
                } else {
                    dao.insert(ScanEntity(deviceId = deviceId, imei1 = imei1, imei2 = imei2,
                        imei1TaxPayment = s1, imei2TaxPayment = s2, brand = brand, model = model))
                }
                SyncWorker.scheduleNow(applicationContext)
                    Toast.makeText(this@ResultActivity, "Result save ပြီးပြီ", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@ResultActivity, "Save error: ${e.message}", Toast.LENGTH_LONG).show()
            }
            startActivity(Intent(this@ResultActivity, HistoryActivity::class.java))
            finish()
        }
    }
}
