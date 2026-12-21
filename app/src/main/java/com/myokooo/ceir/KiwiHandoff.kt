package com.myokooo.ceir

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * CEIR TEST build: Rescan (History + Cloud History) routes to the same
 * built-in WebView path as Check — no Kiwi/external browser handoff.
 * TEST marker: rescan-webview
 */
object KiwiHandoff {
    fun open(context: Context, imei1: String, imei2: String?) {
        // Fresh check session must not inherit a stale reset signal
        MainActivity.resetSignal = false
        Log.d("CEIR", "TEST rescan-webview: routing Rescan to built-in WebView")
        context.startActivity(Intent(context, MainActivity::class.java).apply {
            putExtra("imei1", imei1)
            putExtra("imei2", imei2 ?: "")
        })
    }
}
