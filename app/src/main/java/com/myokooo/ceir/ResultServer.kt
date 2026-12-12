package com.myokooo.ceir

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.myokooo.ceir.data.AppDatabase
import com.myokooo.ceir.data.ScanEntity
import com.myokooo.ceir.sync.SyncWorker
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.URLDecoder

class ResultServer : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("result", "Result", NotificationManager.IMPORTANCE_LOW))
        startForeground(7, Notification.Builder(this, "result").setContentTitle("CEIR Scanner").setContentText("Result စောင့်နေတယ်").setSmallIcon(android.R.drawable.ic_dialog_info).build())
        scope.launch {
            try {
                ServerSocket(18765).use { server ->
                    while (true) {
                        val socket = server.accept()
                        launch {
                            try {
                                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                                val line = reader.readLine() ?: ""
                                val path = line.split(" ").getOrNull(1) ?: ""
                                val query = path.substringAfter("?", "")
                                val params = query.split("&").mapNotNull {
                                    val p = it.split("=", limit = 2)
                                    if (p.size == 2) p[0] to URLDecoder.decode(p[1], "UTF-8") else null
                                }.toMap()
                                val imei1 = params["imei1"] ?: ""
                                if (imei1.isNotEmpty()) {
                                    val dao = AppDatabase.get(applicationContext).scanDao()
                                    val imei2 = params["imei2"]
                                    val existing = dao.findByImeiPair(imei1, imei2)
                                    val deviceId = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
                                    if (existing != null) {
                                        val same = existing.imei1 == imei1
                                        dao.insert(existing.copy(
                                            imei1TaxPayment = if (same) params["s1"] else params["s2"],
                                            imei2TaxPayment = if (same) params["s2"] else params["s1"],
                                            brand = params["brand"] ?: existing.brand,
                                            model = params["model"] ?: existing.model,
                                            scannedAt = System.currentTimeMillis(), syncStatus = 0))
                                    } else {
                                        dao.insert(ScanEntity(deviceId = deviceId, imei1 = imei1, imei2 = imei2,
                                            imei1TaxPayment = params["s1"], imei2TaxPayment = params["s2"],
                                            brand = params["brand"], model = params["model"]))
                                    }
                                }
                                com.myokooo.ceir.sync.SyncWorker.scheduleNow(applicationContext)
                                val out = socket.getOutputStream()
                                out.write("HTTP/1.1 200 OK\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Private-Network: true\r\nAccess-Control-Allow-Methods: GET, OPTIONS\r\nAccess-Control-Allow-Headers: *\r\nContent-Length: 2\r\n\r\nOK".toByteArray())
                                out.flush()
                            } catch (_: Exception) {
                            } finally { try { socket.close() } catch (_: Exception) {} }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return START_STICKY
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
