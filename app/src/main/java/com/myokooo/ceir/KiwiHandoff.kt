package com.myokooo.ceir

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

object KiwiHandoff {
    fun open(context: Context, imei1: String, imei2: String?) {
        try { context.startForegroundService(Intent(context, ResultServer::class.java)) } catch (_: Exception) {}
        val url = buildString {
            append("https://ceir.gov.mm/pay-tax?ceir_imei1=")
            append(Uri.encode(imei1))
            if (!imei2.isNullOrBlank()) {
                append("&ceir_imei2=")
                append(Uri.encode(imei2))
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.kiwibrowser.browser")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("com.android.browser.application_id", context.packageName)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (e2: Exception) {
                Toast.makeText(context, "Kiwi browser မရှိပါ", Toast.LENGTH_LONG).show()
            }
        }
    }
}
